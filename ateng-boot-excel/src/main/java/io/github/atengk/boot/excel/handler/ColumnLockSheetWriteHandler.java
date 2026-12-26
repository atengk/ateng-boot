package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.excel.annotation.ExcelColumnLock;
import io.github.atengk.boot.excel.util.ExcelColumnMetadataResolver;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.metadata.Head;
import org.apache.fesod.sheet.write.handler.CellWriteHandler;
import org.apache.fesod.sheet.write.handler.SheetWriteHandler;
import org.apache.fesod.sheet.write.handler.context.CellWriteHandlerContext;
import org.apache.fesod.sheet.write.handler.context.SheetWriteHandlerContext;
import org.apache.fesod.sheet.write.metadata.holder.WriteSheetHolder;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;

import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Excel 列级防呆只读锁定与工作表保护写入拦截处理器
 * <p>
 * 拦截工作表创建（{@link #afterSheetCreate}）与单元格写出（{@link #afterCellDispose}）事件：
 * <ol>
 *     <li>动态感知运行期列投影（{@code includeColumns} / {@code excludeColumns}），按字段名精准对齐投影后列索引；</li>
 *     <li>对锁定列单元格显式设置锁定样式，对允许编辑的非锁定列单元格显式解除锁定并设置默认列样式；</li>
 *     <li>自动激活工作表保护且严防空密码覆写已由 {@link WatermarkSheetWriteHandler} 设置的非空保护密码。</li>
 * </ol>
 * 基于 {@link ClassValue} 缓存实体锁定元数据，并基于工作簿级 {@link CellStyle} 克隆缓存防突破 POI 64,000 样式上限。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
public class ColumnLockSheetWriteHandler implements SheetWriteHandler, CellWriteHandler, NotRepeatExecutor {

    private static final ClassValue<Optional<ColumnLockMeta>> CLASS_META_CACHE = new ClassValue<>() {
        @Override
        protected Optional<ColumnLockMeta> computeValue(Class<?> type) {
            return doResolveMeta(type);
        }
    };

    private final Class<?> targetClass;
    private final String overridePassword;
    private final Set<Integer> explicitLockedColumns;
    private final Set<Integer> explicitUnlockedColumns;

    /**
     * 工作簿级样式弱引用缓存 (Workbook -> (OriginalStyleIndex -> ModifiedStyle))，避免复用 Handler 时持留已关闭 Workbook
     */
    private final java.util.concurrent.locks.ReentrantLock styleCacheLock = new java.util.concurrent.locks.ReentrantLock();
    private final Map<Workbook, Map<Short, CellStyle>> unlockedStyleCache = new java.util.WeakHashMap<>();
    private final Map<Workbook, Map<Short, CellStyle>> lockedStyleCache = new java.util.WeakHashMap<>();

    public ColumnLockSheetWriteHandler(Class<?> targetClass) {
        this(targetClass, null);
    }

    public ColumnLockSheetWriteHandler(Class<?> targetClass, String password) {
        this.targetClass = targetClass;
        this.overridePassword = password;
        this.explicitLockedColumns = null;
        this.explicitUnlockedColumns = null;
    }

    public ColumnLockSheetWriteHandler(Collection<Integer> lockedColumns, String password) {
        this(lockedColumns, Collections.emptySet(), password);
    }

    public ColumnLockSheetWriteHandler(Collection<Integer> lockedColumns, Collection<Integer> unlockedColumns, String password) {
        this.targetClass = null;
        this.overridePassword = password;
        this.explicitLockedColumns = (lockedColumns != null) ? new HashSet<>(lockedColumns) : Collections.emptySet();
        this.explicitUnlockedColumns = (unlockedColumns != null) ? new HashSet<>(unlockedColumns) : Collections.emptySet();
    }

    @Override
    public String uniqueValue() {
        if (explicitLockedColumns != null) {
            return "AtengColumnLockSheetWriteHandler:explicit:" + explicitLockedColumns + ":" + explicitUnlockedColumns;
        }
        return "AtengColumnLockSheetWriteHandler:class:" + (targetClass != null ? targetClass.getName() : "null");
    }

    /**
     * 判断目标实体类是否声明了列级只读锁定注解
     *
     * @param clazz 待检查实体 Class
     * @return true 表示类或字段标注了有效的 @ExcelColumnLock
     */
    public static boolean hasColumnLock(Class<?> clazz) {
        if (clazz == null) {
            return false;
        }
        return resolveMeta(clazz).map(ColumnLockMeta::hasAnyLock).orElse(false);
    }

    @Override
    public int order() {
        // 保证在 Fesod 默认的 FillStyleCellWriteHandler (order = 50000) 之后执行，防止样式被覆写
        return 70000;
    }

    @Override
    public void afterSheetCreate(SheetWriteHandlerContext context) {
        if (context == null || context.getWriteSheetHolder() == null) {
            return;
        }

        WriteSheetHolder sheetHolder = context.getWriteSheetHolder();
        Sheet sheet = sheetHolder.getSheet();
        Workbook workbook = context.getWriteWorkbookHolder().getWorkbook();
        if (sheet == null || workbook == null) {
            return;
        }

        ColumnLockMeta meta = resolveCurrentMeta();
        if (meta == null || !meta.hasAnyLock()) {
            return;
        }

        // 1. 开启工作表保护（若已由水印等处理器带密码开启保护且当前未显式指定非空密码，则保留既有密码严防覆盖）
        String pwd = (overridePassword != null && !overridePassword.isEmpty()) ? overridePassword : meta.password();
        if (!sheet.getProtect() || (pwd != null && !pwd.isEmpty())) {
            sheet.protectSheet(pwd != null ? pwd : "");
        }

        // 2. 为运行期非锁定列注册默认解锁列样式，便于用户在模板后续行输入（自动适配动态列投影）
        Set<Integer> effectiveUnlockedCols = resolveRuntimeUnlockedColumns(sheetHolder, meta);
        if (!effectiveUnlockedCols.isEmpty()) {
            CellStyle defaultUnlockedStyle = workbook.createCellStyle();
            defaultUnlockedStyle.setLocked(false);
            for (Integer unlockedCol : effectiveUnlockedCols) {
                sheet.setDefaultColumnStyle(unlockedCol, defaultUnlockedStyle);
            }
        }
    }

    @Override
    public void afterCellDispose(CellWriteHandlerContext context) {
        if (context == null || context.getCell() == null || Boolean.TRUE.equals(context.getHead())) {
            // 表头单元格保持 Excel 默认锁定，仅处理正文数据单元格
            return;
        }

        ColumnLockMeta meta = resolveCurrentMeta();
        if (meta == null || !meta.hasAnyLock()) {
            return;
        }

        Cell cell = context.getCell();
        Workbook workbook = cell.getSheet().getWorkbook();
        int columnIndex = context.getColumnIndex() != null ? context.getColumnIndex() : cell.getColumnIndex();
        String fieldName = (context.getHeadData() != null) ? context.getHeadData().getFieldName() : null;

        boolean shouldLock = meta.isLocked(columnIndex, fieldName);
        CellStyle originalStyle = cell.getCellStyle();

        if (shouldLock) {
            cell.setCellStyle(getOrCreateLockedStyle(workbook, originalStyle));
        } else {
            cell.setCellStyle(getOrCreateUnlockedStyle(workbook, originalStyle));
        }
    }

    private Set<Integer> resolveRuntimeUnlockedColumns(WriteSheetHolder sheetHolder, ColumnLockMeta meta) {
        if (explicitLockedColumns != null || sheetHolder.getExcelWriteHeadProperty() == null
                || sheetHolder.getExcelWriteHeadProperty().getHeadMap() == null
                || sheetHolder.getExcelWriteHeadProperty().getHeadMap().isEmpty()) {
            return meta.unlockedColumns();
        }
        Set<Integer> result = new HashSet<>();
        for (Map.Entry<Integer, Head> entry : sheetHolder.getExcelWriteHeadProperty().getHeadMap().entrySet()) {
            Head head = entry.getValue();
            String fieldName = head != null ? head.getFieldName() : null;
            if (!meta.isLocked(entry.getKey(), fieldName)) {
                result.add(entry.getKey());
            }
        }
        return result;
    }

    private CellStyle getOrCreateUnlockedStyle(Workbook workbook, CellStyle originalStyle) {
        return getOrCreateStyle(unlockedStyleCache, workbook, originalStyle, false);
    }

    private CellStyle getOrCreateLockedStyle(Workbook workbook, CellStyle originalStyle) {
        return getOrCreateStyle(lockedStyleCache, workbook, originalStyle, true);
    }

    private CellStyle getOrCreateStyle(Map<Workbook, Map<Short, CellStyle>> cache,
                                       Workbook workbook,
                                       CellStyle originalStyle,
                                       boolean locked) {
        Map<Short, CellStyle> map;
        styleCacheLock.lock();
        try {
            map = cache.computeIfAbsent(workbook, wb -> new ConcurrentHashMap<>());
        } finally {
            if (styleCacheLock.isHeldByCurrentThread()) {
                styleCacheLock.unlock();
            }
        }
        short key = originalStyle != null ? originalStyle.getIndex() : (short) -1;
        return map.computeIfAbsent(key, k -> {
            CellStyle clone = workbook.createCellStyle();
            if (originalStyle != null) {
                clone.cloneStyleFrom(originalStyle);
            }
            clone.setLocked(locked);
            return clone;
        });
    }

    private ColumnLockMeta resolveCurrentMeta() {
        if (explicitLockedColumns != null) {
            return new ColumnLockMeta(
                    overridePassword != null ? overridePassword : "",
                    explicitLockedColumns,
                    explicitUnlockedColumns,
                    Collections.emptySet(),
                    Collections.emptySet(),
                    !explicitLockedColumns.isEmpty()
            );
        }
        if (targetClass != null) {
            return resolveMeta(targetClass).orElse(null);
        }
        return null;
    }

    private static Optional<ColumnLockMeta> resolveMeta(Class<?> clazz) {
        return CLASS_META_CACHE.get(clazz);
    }

    private static Optional<ColumnLockMeta> doResolveMeta(Class<?> clazz) {
        if (clazz == null) {
            return Optional.empty();
        }

        ExcelColumnLock classLock = clazz.getAnnotation(ExcelColumnLock.class);
        String password = (classLock != null) ? classLock.password() : "";
        boolean classDefaultLocked = (classLock != null && classLock.locked());

        List<ExcelColumnMetadataResolver.ColumnMetadata> columns = ExcelColumnMetadataResolver.resolve(clazz).columns();
        boolean hasFieldAnnotations = columns.stream().anyMatch(col -> col.field().isAnnotationPresent(ExcelColumnLock.class));
        Set<Integer> lockedColumns = new HashSet<>();
        Set<Integer> unlockedColumns = new HashSet<>();
        Set<String> lockedFields = new HashSet<>();
        Set<String> unlockedFields = new HashSet<>();

        for (ExcelColumnMetadataResolver.ColumnMetadata col : columns) {
            int columnIndex = col.columnIndex();
            Field field = col.field();
            ExcelColumnLock fieldLock = field.getAnnotation(ExcelColumnLock.class);
            boolean locked;
            if (fieldLock != null) {
                if (password.isEmpty() && !fieldLock.password().isEmpty()) {
                    password = fieldLock.password();
                }
                locked = fieldLock.locked();
            } else {
                locked = !hasFieldAnnotations && classDefaultLocked;
            }
            if (locked) {
                lockedColumns.add(columnIndex);
                lockedFields.add(col.fieldName());
            } else {
                unlockedColumns.add(columnIndex);
                unlockedFields.add(col.fieldName());
            }
        }

        boolean hasAnyLock = classDefaultLocked || hasFieldAnnotations || !lockedColumns.isEmpty();
        if (!hasAnyLock) {
            return Optional.empty();
        }

        return Optional.of(new ColumnLockMeta(
                password,
                Collections.unmodifiableSet(lockedColumns),
                Collections.unmodifiableSet(unlockedColumns),
                Collections.unmodifiableSet(lockedFields),
                Collections.unmodifiableSet(unlockedFields),
                true
        ));
    }

    /**
     * 列级只读锁定元数据记录
     */
    public record ColumnLockMeta(
            String password,
            Set<Integer> lockedColumns,
            Set<Integer> unlockedColumns,
            Set<String> lockedFields,
            Set<String> unlockedFields,
            boolean hasAnyLock
    ) {
        public boolean isLocked(int columnIndex) {
            return lockedColumns.contains(columnIndex);
        }

        public boolean isLocked(int columnIndex, String fieldName) {
            if (fieldName != null && (!lockedFields.isEmpty() || !unlockedFields.isEmpty())) {
                if (lockedFields.contains(fieldName)) {
                    return true;
                }
                if (unlockedFields.contains(fieldName)) {
                    return false;
                }
            }
            return isLocked(columnIndex);
        }
    }
}
