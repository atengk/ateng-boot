package io.github.atengk.boot.mybatisplus.dynamicsql;

import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import io.github.atengk.boot.mybatisplus.properties.DynamicSqlProperties;
import org.apache.ibatis.mapping.SqlCommandType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.InputStream;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 基于类路径与文件系统资源的外部动态 SQL 加载器
 * <p>
 * 扫描并解析包含 {@code <dynamic-sql>} 或 {@code <mapper>} 的外部 XML 资源片段，
 * 落实 OWASP XXE Fail-Closed 防护、{@code resultType} 包前缀白名单校验、CDATA 与动态标签安全保真提取，
 * 并支持在 XML 语句属性中声明数据权限元数据（{@code dataScopeAlias} / {@code dataScopeTable} /
 * {@code dataScopeDeptColumn} / {@code dataScopeUserColumn} / {@code dataScopeType} / {@code dataScopeIgnore}）。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class ResourceExternalSqlLoader implements ExternalSqlLoader {

    private static final Logger log = LoggerFactory.getLogger(ResourceExternalSqlLoader.class);

    private final DynamicSqlProperties properties;
    private final ResourcePatternResolver resourceResolver;

    public ResourceExternalSqlLoader(DynamicSqlProperties properties) {
        this.properties = Objects.requireNonNull(properties, "DynamicSqlProperties must not be null");
        this.resourceResolver = new PathMatchingResourcePatternResolver();
    }

    public ResourceExternalSqlLoader(DynamicSqlProperties properties, ResourcePatternResolver resourceResolver) {
        this.properties = Objects.requireNonNull(properties, "DynamicSqlProperties must not be null");
        this.resourceResolver = Objects.requireNonNull(resourceResolver, "ResourcePatternResolver must not be null");
    }

    @Override
    public List<DynamicSqlDefinition> loadAll() {
        List<String> locations = properties.getLocations();
        if (locations == null || locations.isEmpty()) {
            return Collections.emptyList();
        }

        Map<String, DynamicSqlDefinition> definitionMap = new LinkedHashMap<>();
        for (String location : locations) {
            if (!StringUtils.hasText(location)) {
                continue;
            }
            try {
                Resource[] resources = resourceResolver.getResources(location.trim());
                if (resources == null || resources.length == 0) {
                    continue;
                }
                for (Resource resource : resources) {
                    if (resource != null && resource.exists() && resource.isReadable()) {
                        parseResource(resource, definitionMap, null);
                    }
                }
            } catch (SecurityException se) {
                throw se;
            } catch (Exception e) {
                if (properties.isFailFastOnLoadError()) {
                    throw new IllegalStateException("扫描外部动态 SQL 资源路径失败: [" + location + "]", e);
                }
                log.warn("扫描外部动态 SQL 资源路径失败，跳过该路径: [{}], 原因: {}", location, e.getMessage());
            }
        }
        return new ArrayList<>(definitionMap.values());
    }

    /**
     * 按 ID 精准检索外部动态 SQL 定义，命中目标语句后立即短路停止后续文件解析
     *
     * @param id 语句唯一标识
     * @return 命中的动态 SQL 定义
     */
    @Override
    public Optional<DynamicSqlDefinition> loadById(String id) {
        if (!StringUtils.hasText(id)) {
            return Optional.empty();
        }
        String targetId = id.trim();
        List<String> locations = properties.getLocations();
        if (locations == null || locations.isEmpty()) {
            return Optional.empty();
        }

        Map<String, DynamicSqlDefinition> matched = new LinkedHashMap<>(2);
        for (String location : locations) {
            if (!StringUtils.hasText(location)) {
                continue;
            }
            try {
                Resource[] resources = resourceResolver.getResources(location.trim());
                if (resources == null || resources.length == 0) {
                    continue;
                }
                for (Resource resource : resources) {
                    if (resource != null && resource.exists() && resource.isReadable()) {
                        parseResource(resource, matched, targetId);
                        if (matched.containsKey(targetId)) {
                            return Optional.of(matched.get(targetId));
                        }
                    }
                }
            } catch (SecurityException se) {
                throw se;
            } catch (Exception e) {
                if (properties.isFailFastOnLoadError()) {
                    throw new IllegalStateException("按 ID 检索外部动态 SQL 资源失败: [" + location + "]", e);
                }
                log.warn("按 ID 检索外部动态 SQL 资源失败，跳过路径: [{}], 原因: {}", location, e.getMessage());
            }
        }
        return Optional.empty();
    }

    /**
     * 解析单个 XML 资源文件中的动态 SQL 语句
     *
     * @param resource      目标资源
     * @param definitionMap 结果收集表
     * @param targetId      仅解析指定 ID 时非空，全量加载时为 null
     */
    private void parseResource(Resource resource, Map<String, DynamicSqlDefinition> definitionMap, String targetId) {
        DocumentBuilderFactory factory = createSecureDocumentBuilderFactory();
        TransformerFactory transformerFactory = createSecureTransformerFactory();

        try (InputStream inputStream = resource.getInputStream()) {
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(inputStream);
            Element root = document.getDocumentElement();
            if (root == null) {
                return;
            }

            Transformer transformer = transformerFactory.newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");

            NodeList childNodes = root.getChildNodes();
            for (int i = 0; i < childNodes.getLength(); i++) {
                Node node = childNodes.item(i);
                if (node.getNodeType() != Node.ELEMENT_NODE) {
                    continue;
                }
                Element element = (Element) node;
                String tagName = element.getTagName().toLowerCase(Locale.ROOT);
                if (!isStatementTag(tagName)) {
                    continue;
                }
                if (targetId != null) {
                    String rawId = element.getAttribute("id");
                    if (!StringUtils.hasText(rawId) || !targetId.equals(rawId.trim())) {
                        continue;
                    }
                }
                DynamicSqlDefinition def = parseStatementElement(element, tagName, transformer);
                if (def != null) {
                    definitionMap.put(def.getId(), def);
                    if (targetId != null && targetId.equals(def.getId())) {
                        return;
                    }
                }
            }
        } catch (SecurityException se) {
            throw se;
        } catch (Exception e) {
            if (properties.isFailFastOnLoadError()) {
                throw new IllegalStateException("解析外部动态 SQL 资源文件失败: [" + resource.getDescription() + "]", e);
            }
            log.error("解析外部动态 SQL 资源文件失败: [{}], 原因: {}", resource.getDescription(), e.getMessage(), e);
        }
    }

    /**
     * 构建严格符合 OWASP XXE Fail-Closed 标准的 DocumentBuilderFactory
     * 任一安全特性无法生效时立即抛出异常阻断解析，严禁降级放行不安全 XML 解析器
     */
    private static DocumentBuilderFactory createSecureDocumentBuilderFactory() {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setNamespaceAware(false);
            return factory;
        } catch (Exception ex) {
            throw new IllegalStateException("XML 解析器 XXE 安全加固失败，已 Fail-Closed 阻断外部 XML 加载", ex);
        }
    }

    /**
     * 构建严格符合 OWASP 安全标准的 TransformerFactory（禁止访问外部 DTD 与样式表）
     */
    private static TransformerFactory createSecureTransformerFactory() {
        try {
            TransformerFactory transformerFactory = TransformerFactory.newInstance();
            transformerFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            return transformerFactory;
        } catch (Exception ex) {
            throw new IllegalStateException("XML Transformer 安全加固失败，已 Fail-Closed 阻断外部 XML 序列化", ex);
        }
    }

    private boolean isStatementTag(String tagName) {
        return "statement".equals(tagName)
                || "select".equals(tagName)
                || "insert".equals(tagName)
                || "update".equals(tagName)
                || "delete".equals(tagName);
    }

    /**
     * 将 statement/select/insert/update/delete 节点解析为 DynamicSqlDefinition
     */
    private DynamicSqlDefinition parseStatementElement(Element element, String tagName, Transformer transformer) {
        String id = element.getAttribute("id");
        if (!StringUtils.hasText(id)) {
            log.warn("动态 SQL 语句节点缺少 id 属性，已忽略: {}", element.getTagName());
            return null;
        }

        // 解析 SqlCommandType
        SqlCommandType commandType = resolveCommandType(element, tagName);

        // 解析 resultType（带包前缀白名单安全校验）
        Class<?> resultClass = resolveResultType(element);

        // 解析 description
        String description = element.getAttribute("description");

        // 解析可选的数据权限声明属性
        List<DataScope> dataScopes = resolveDataScopes(element);

        // 提取内部完整 XML SQL 脚本文本（保留 CDATA 与动态 XML 节点转义完整性）
        String innerXml = extractInnerXml(element, transformer);
        if (!StringUtils.hasText(innerXml)) {
            log.warn("动态 SQL 语句 [{}] 的脚本文本为空，已忽略", id);
            return null;
        }

        return DynamicSqlDefinition.builder()
                .id(id.trim())
                .sqlScript(innerXml)
                .commandType(commandType)
                .resultType(resultClass)
                .description(description)
                .autoScriptWrap(properties.isAutoScriptWrap())
                .dataScopes(dataScopes)
                .build();
    }

    private SqlCommandType resolveCommandType(Element element, String tagName) {
        return switch (tagName) {
            case "select" -> SqlCommandType.SELECT;
            case "insert" -> SqlCommandType.INSERT;
            case "update" -> SqlCommandType.UPDATE;
            case "delete" -> SqlCommandType.DELETE;
            default -> {
                String cmdAttr = element.getAttribute("commandType");
                if (StringUtils.hasText(cmdAttr)) {
                    try {
                        yield SqlCommandType.valueOf(cmdAttr.trim().toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        yield SqlCommandType.SELECT;
                    }
                }
                yield SqlCommandType.SELECT;
            }
        };
    }

    /**
     * 安全解析外部 XML 指定的 {@code resultType}，强校验 {@code allowedResultTypePackages} 包前缀白名单
     */
    private Class<?> resolveResultType(Element element) {
        String resultTypeAttr = element.getAttribute("resultType");
        if (!StringUtils.hasText(resultTypeAttr)) {
            return Map.class;
        }
        String className = resultTypeAttr.trim();
        validateResultTypeWhitelist(className);
        try {
            return ClassUtils.forName(className, ClassUtils.getDefaultClassLoader());
        } catch (Exception e) {
            if (properties.isFailFastOnLoadError()) {
                throw new IllegalStateException("无法加载动态 SQL 指定的 resultType [" + className + "]", e);
            }
            log.warn("无法加载动态 SQL 指定的 resultType [{}]，将回退为 Map.class", className);
            return Map.class;
        }
    }

    private void validateResultTypeWhitelist(String className) {
        List<String> allowedPackages = properties.getAllowedResultTypePackages();
        if (allowedPackages == null || allowedPackages.isEmpty()) {
            return;
        }
        if (className.startsWith("java.")) {
            return;
        }
        for (String pkg : allowedPackages) {
            if (!StringUtils.hasText(pkg)) {
                continue;
            }
            String prefix = pkg.trim();
            if (className.equals(prefix) || className.startsWith(prefix + ".")
                    || (prefix.endsWith(".") && className.startsWith(prefix))) {
                return;
            }
        }
        throw new SecurityException("外部动态 SQL 指定的 resultType [" + className
                + "] 未命中 allowedResultTypePackages 白名单，已阻断不安全类加载");
    }

    /**
     * 从 XML 语句节点属性中解析声明式数据权限元数据，合成标准 {@link DataScope} 注解代理供拦截器统一治理
     */
    private List<DataScope> resolveDataScopes(Element element) {
        String alias = element.getAttribute("dataScopeAlias");
        String table = element.getAttribute("dataScopeTable");
        String deptColumn = element.getAttribute("dataScopeDeptColumn");
        String userColumn = element.getAttribute("dataScopeUserColumn");
        String type = element.getAttribute("dataScopeType");
        String ignoreAttr = element.getAttribute("dataScopeIgnore");

        boolean hasScopeConfig = StringUtils.hasText(alias)
                || StringUtils.hasText(table)
                || StringUtils.hasText(deptColumn)
                || StringUtils.hasText(userColumn)
                || StringUtils.hasText(type)
                || StringUtils.hasText(ignoreAttr);
        if (!hasScopeConfig) {
            return Collections.emptyList();
        }

        String finalAlias = StringUtils.hasText(alias) ? alias.trim() : "";
        String finalTable = StringUtils.hasText(table) ? table.trim() : "";
        String finalDeptColumn = StringUtils.hasText(deptColumn) ? deptColumn.trim() : "dept_id";
        String finalUserColumn = StringUtils.hasText(userColumn) ? userColumn.trim() : "user_id";
        String finalType = StringUtils.hasText(type) ? type.trim() : "";
        boolean finalIgnore = Boolean.parseBoolean(ignoreAttr);

        return List.of(createSyntheticDataScope(finalAlias, finalTable, finalDeptColumn, finalUserColumn, finalIgnore, finalType));
    }

    /**
     * 合成符合 JDK 注解规范（含 equals/hashCode/toString/annotationType）的 {@link DataScope} 动态代理实例
     */
    public static DataScope createSyntheticDataScope(String alias,
                                                     String table,
                                                     String deptColumn,
                                                     String userColumn,
                                                     boolean ignore,
                                                     String type) {
        String safeAlias = alias != null ? alias : "";
        String safeTable = table != null ? table : "";
        String safeDept = (deptColumn != null && !deptColumn.isBlank()) ? deptColumn : "dept_id";
        String safeUser = (userColumn != null && !userColumn.isBlank()) ? userColumn : "user_id";
        String safeType = type != null ? type : "";

        return (DataScope) Proxy.newProxyInstance(
                DataScope.class.getClassLoader(),
                new Class<?>[]{DataScope.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "alias" -> safeAlias;
                    case "table" -> safeTable;
                    case "deptColumn" -> safeDept;
                    case "userColumn" -> safeUser;
                    case "ignore" -> ignore;
                    case "type" -> safeType;
                    case "annotationType" -> DataScope.class;
                    case "toString" -> "@DataScope(alias=" + safeAlias + ", table=" + safeTable
                            + ", deptColumn=" + safeDept + ", userColumn=" + safeUser
                            + ", ignore=" + ignore + ", type=" + safeType + ")";
                    case "hashCode" -> Objects.hash(safeAlias, safeTable, safeDept, safeUser, ignore, safeType);
                    case "equals" -> {
                        Object other = (args != null && args.length == 1) ? args[0] : null;
                        if (other == proxy) {
                            yield true;
                        }
                        if (!(other instanceof DataScope ds)) {
                            yield false;
                        }
                        yield Objects.equals(safeAlias, ds.alias())
                                && Objects.equals(safeTable, ds.table())
                                && Objects.equals(safeDept, ds.deptColumn())
                                && Objects.equals(safeUser, ds.userColumn())
                                && ignore == ds.ignore()
                                && Objects.equals(safeType, ds.type());
                    }
                    default -> method.getDefaultValue();
                }
        );
    }

    /**
     * 提取语句节点内部 SQL 文本：
     * - 当语句包含 MyBatis 动态 XML 子节点（如 {@code <where>/<if>/<foreach>/<script>}）时，
     *   完整保留 {@code <![CDATA[...]]>} 包裹并对普通文本节点中的 {@code & / < / >} 执行 XML 实体转义，
     *   避免交给 MyBatis XMLLanguageDriver 二次解析时被裸比较符破坏；
     * - 当语句为纯文本 SQL（不含动态 XML 子节点）时，直接拼接原始 SQL 文本以兼容 MyBatis RawSqlSource。
     */
    private String extractInnerXml(Element element, Transformer transformer) {
        NodeList children = element.getChildNodes();
        boolean hasElementChild = false;
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() == Node.ELEMENT_NODE) {
                hasElementChild = true;
                break;
            }
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            short nodeType = child.getNodeType();
            if (nodeType == Node.TEXT_NODE) {
                String text = child.getNodeValue();
                if (text != null) {
                    sb.append(hasElementChild ? escapeXmlText(text) : text);
                }
            } else if (nodeType == Node.CDATA_SECTION_NODE) {
                String cdata = child.getNodeValue();
                if (cdata != null) {
                    if (hasElementChild) {
                        sb.append("<![CDATA[").append(cdata).append("]]>");
                    } else {
                        sb.append(cdata);
                    }
                }
            } else if (nodeType == Node.ELEMENT_NODE) {
                try {
                    StringWriter writer = new StringWriter();
                    transformer.transform(new DOMSource(child), new StreamResult(writer));
                    sb.append(writer.toString());
                } catch (Exception e) {
                    if (properties.isFailFastOnLoadError()) {
                        throw new IllegalStateException("序列化外部动态 SQL 子节点失败: " + child.getNodeName(), e);
                    }
                    sb.append(child.getTextContent());
                }
            }
        }
        return sb.toString().trim();
    }

    private static String escapeXmlText(String text) {
        StringBuilder escaped = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
