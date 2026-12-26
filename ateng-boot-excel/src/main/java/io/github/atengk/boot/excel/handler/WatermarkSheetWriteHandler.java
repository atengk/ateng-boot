package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.excel.util.ExcelWatermarkUtil;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.write.handler.SheetWriteHandler;
import org.apache.fesod.sheet.write.handler.context.SheetWriteHandlerContext;
import org.apache.poi.openxml4j.opc.PackagePartName;
import org.apache.poi.openxml4j.opc.PackageRelationship;
import org.apache.poi.openxml4j.opc.PackageRelationshipTypes;
import org.apache.poi.openxml4j.opc.TargetMode;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFPictureData;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTWorksheet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * 工作表半透明防拍照暗水印与只读保护拦截器
 * <p>
 * 在工作表创建完毕后（{@code afterSheetCreate}），将包含指定文字的半透明倾斜防伪切片（默认 -30°，支持自定义倾斜角度）
 * 注入为工作表底层背景图（Background Picture），通过读取 {@link XSSFWorkbook#getAllPictures()} 真实 {@link PackagePartName}
 * 确保与 {@code @ExcelImage} 及模板内置图片混用时 100% 精准关联；同时支持配置密码对工作表实施只读防篡改保护。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public class WatermarkSheetWriteHandler implements SheetWriteHandler, NotRepeatExecutor {

    private static final Logger log = LoggerFactory.getLogger(WatermarkSheetWriteHandler.class);

    private final String watermarkText;
    private final String protectionPassword;
    private final double angle;

    public WatermarkSheetWriteHandler(String watermarkText) {
        this(watermarkText, null, ExcelWatermarkUtil.DEFAULT_ANGLE);
    }

    public WatermarkSheetWriteHandler(String watermarkText, double angle) {
        this(watermarkText, null, angle);
    }

    public WatermarkSheetWriteHandler(String watermarkText, String protectionPassword) {
        this(watermarkText, protectionPassword, ExcelWatermarkUtil.DEFAULT_ANGLE);
    }

    public WatermarkSheetWriteHandler(String watermarkText, String protectionPassword, double angle) {
        this.watermarkText = watermarkText;
        this.protectionPassword = protectionPassword;
        this.angle = Double.isFinite(angle) ? angle : ExcelWatermarkUtil.DEFAULT_ANGLE;
    }

    @Override
    public String uniqueValue() {
        return "AtengWatermarkSheetWriteHandler";
    }

    @Override
    public void afterSheetCreate(SheetWriteHandlerContext context) {
        if (context == null || context.getWriteSheetHolder() == null) {
            return;
        }

        Sheet sheet = context.getWriteSheetHolder().getSheet();
        Workbook workbook = context.getWriteWorkbookHolder().getWorkbook();

        // 1. 注入全屏防拍照半透明暗水印底图
        if (watermarkText != null && !watermarkText.isBlank()) {
            applyWatermark(workbook, sheet, watermarkText);
        }

        // 2. 注入只读防篡改密码锁定
        if (protectionPassword != null && !protectionPassword.isBlank()) {
            sheet.protectSheet(protectionPassword);
        }
    }

    private void applyWatermark(Workbook workbook, Sheet sheet, String text) {
        try {
            byte[] pngBytes = ExcelWatermarkUtil.createWatermarkImage(text, angle);
            if (pngBytes.length == 0) {
                return;
            }

            XSSFSheet xssfSheet = resolveXSSFSheet(sheet);
            XSSFWorkbook xssfWorkbook = resolveXSSFWorkbook(workbook);
            if (xssfSheet == null || xssfWorkbook == null) {
                return;
            }

            int pictureIdx = workbook.addPicture(pngBytes, Workbook.PICTURE_TYPE_PNG);
            List<XSSFPictureData> allPictures = xssfWorkbook.getAllPictures();
            if (pictureIdx < 0 || pictureIdx >= allPictures.size()) {
                return;
            }
            // 读取 POI 实际生成的精确 PackagePartName，避免与 @ExcelImage JPEG/GIF 或模板图片混用时路径错位
            PackagePartName ppn = allPictures.get(pictureIdx).getPackagePart().getPartName();
            PackageRelationship pr = xssfSheet.getPackagePart()
                    .addRelationship(ppn, TargetMode.INTERNAL, PackageRelationshipTypes.IMAGE_PART);

            CTWorksheet ctWorksheet = xssfSheet.getCTWorksheet();
            if (ctWorksheet.getPicture() != null) {
                ctWorksheet.getPicture().setId(pr.getId());
            } else {
                ctWorksheet.addNewPicture().setId(pr.getId());
            }
        } catch (Exception e) {
            log.warn("设置 Excel 水印背景失败，跳过水印注入: {}", e.getMessage());
        }
    }

    private static XSSFWorkbook resolveXSSFWorkbook(Workbook workbook) {
        if (workbook instanceof XSSFWorkbook xssfWorkbook) {
            return xssfWorkbook;
        }
        if (workbook instanceof SXSSFWorkbook sxssfWorkbook) {
            return sxssfWorkbook.getXSSFWorkbook();
        }
        return null;
    }

    private XSSFSheet resolveXSSFSheet(Sheet sheet) {
        if (sheet instanceof XSSFSheet xssfSheet) {
            return xssfSheet;
        }
        if (sheet instanceof SXSSFSheet sxssfSheet) {
            SXSSFWorkbook sxssfWorkbook = sxssfSheet.getWorkbook();
            if (sxssfWorkbook != null && sxssfWorkbook.getXSSFWorkbook() != null) {
                return sxssfWorkbook.getXSSFWorkbook().getSheet(sxssfSheet.getSheetName());
            }
        }
        return null;
    }

    public String getWatermarkText() {
        return watermarkText;
    }

    public String getProtectionPassword() {
        return protectionPassword;
    }

    public double getAngle() {
        return angle;
    }
}
