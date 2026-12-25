package io.github.atengk.boot.core.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * 通用树形结构构建工具
 * 基于纯函数式接口与哈希表两遍扫描算法，以 O(N) 线性时间复杂度实现非侵入式父子级联树装配
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class TreeUtil {

    private TreeUtil() {
    }

    /**
     * 将平面扁平列表组装为树形嵌套结构（O(N) 线性时间复杂度，支持指定父级 ID）
     *
     * @param list           平面节点列表
     * @param rootParentId   根节点的父节点 ID（如 null、0L、0 或 -1 等）
     * @param idGetter       当前节点 ID 提取函数
     * @param parentIdGetter 父节点 ID 提取函数
     * @param childrenSetter 子节点列表回写函数
     * @param <T>            节点实体类型
     * @param <ID>           节点 ID 类型
     * @return 根节点列表；入参列表为空或无匹配根节点时返回空列表（空安全）
     */
    public static <T, ID> List<T> build(
            List<T> list,
            ID rootParentId,
            Function<T, ID> idGetter,
            Function<T, ID> parentIdGetter,
            BiConsumer<T, List<T>> childrenSetter
    ) {
        Objects.requireNonNull(parentIdGetter, "parentIdGetter 提取函数不能为空");
        java.util.function.Predicate<T> rootPredicate = node -> Objects.equals(parentIdGetter.apply(node), rootParentId);
        return build(list, rootPredicate, idGetter, parentIdGetter, childrenSetter);
    }

    /**
     * 将平面扁平列表组装为树形嵌套结构（O(N) 线性时间复杂度，基于自定义谓词匹配多根节点）
     * 适用于根节点父级 ID 不唯一、非列表内父级、或需要按复杂规则判定根节点的森林装配场景
     *
     * @param list           平面节点列表
     * @param rootPredicate  根节点判定谓词（返回 true 表示该节点作为顶级根节点）
     * @param idGetter       当前节点 ID 提取函数
     * @param parentIdGetter 父节点 ID 提取函数
     * @param childrenSetter 子节点列表回写函数
     * @param <T>            节点实体类型
     * @param <ID>           节点 ID 类型
     * @return 根节点列表；入参列表为空或无匹配根节点时返回空列表（空安全）
     */
    public static <T, ID> List<T> build(
            List<T> list,
            java.util.function.Predicate<T> rootPredicate,
            Function<T, ID> idGetter,
            Function<T, ID> parentIdGetter,
            BiConsumer<T, List<T>> childrenSetter
    ) {
        if (list == null || list.isEmpty()) {
            return Collections.emptyList();
        }
        Objects.requireNonNull(rootPredicate, "rootPredicate 判定谓词不能为空");
        Objects.requireNonNull(idGetter, "idGetter 提取函数不能为空");
        Objects.requireNonNull(parentIdGetter, "parentIdGetter 提取函数不能为空");
        Objects.requireNonNull(childrenSetter, "childrenSetter 回写函数不能为空");

        // 1. 第一遍扫描：按 parentId 将所有子节点归类至哈希表，保留原有相对次序（跳过 null 脏数据与自环节点）
        Map<ID, List<T>> parentChildrenMap = new LinkedHashMap<>();
        for (T node : list) {
            if (node == null) {
                continue;
            }
            ID id = idGetter.apply(node);
            if (id == null) {
                continue;
            }
            ID parentId = parentIdGetter.apply(node);
            if (Objects.equals(id, parentId)) {
                // 跳过 id == parentId 的自环挂载，防止构建出无限递归树
                continue;
            }
            parentChildrenMap.computeIfAbsent(parentId, k -> new ArrayList<>()).add(node);
        }

        // 2. 第二遍扫描：为每个节点精准挂载独立子节点列表（跳过 id == null 防止误挂载所有根节点，并隔离重复 ID 列表共享）
        for (T node : list) {
            if (node == null) {
                continue;
            }
            ID id = idGetter.apply(node);
            if (id == null) {
                childrenSetter.accept(node, Collections.emptyList());
                continue;
            }
            List<T> rawChildren = parentChildrenMap.get(id);
            if (rawChildren == null || rawChildren.isEmpty()) {
                childrenSetter.accept(node, Collections.emptyList());
            } else {
                List<T> isolated = new ArrayList<>(rawChildren.size());
                for (T child : rawChildren) {
                    if (child != node) {
                        isolated.add(child);
                    }
                }
                childrenSetter.accept(node, isolated.isEmpty() ? Collections.emptyList() : isolated);
            }
        }

        // 3. 提取根节点集合（过滤 id == null 的脏节点）
        List<T> roots = new ArrayList<>();
        for (T node : list) {
            if (node != null && idGetter.apply(node) != null && rootPredicate.test(node)) {
                roots.add(node);
            }
        }
        return roots;
    }

    /**
     * 将平面扁平列表组装为树形嵌套结构（build 谓词重载的无歧义别名）
     *
     * @param list           平面节点列表
     * @param rootPredicate  根节点判定谓词
     * @param idGetter       当前节点 ID 提取函数
     * @param parentIdGetter 父节点 ID 提取函数
     * @param childrenSetter 子节点列表回写函数
     * @param <T>            节点实体类型
     * @param <ID>           节点 ID 类型
     * @return 根节点列表
     */
    public static <T, ID> List<T> buildForest(
            List<T> list,
            java.util.function.Predicate<T> rootPredicate,
            Function<T, ID> idGetter,
            Function<T, ID> parentIdGetter,
            BiConsumer<T, List<T>> childrenSetter
    ) {
        return build(list, rootPredicate, idGetter, parentIdGetter, childrenSetter);
    }

    /**
     * 递归剪枝过滤树形结构
     * 若某节点本身匹配谓词，或其任意后代节点存在匹配，则保留该节点与通往匹配子节点的祖先链路；其余未匹配节点剔除
     *
     * @param roots          根节点列表
     * @param predicate      节点匹配断言（返回 true 表示该节点需要保留）
     * @param childrenGetter 子节点集合提取函数
     * @param childrenSetter 子节点集合回写函数
     * @param <T>            节点实体类型
     * @return 剪枝过滤后的根节点集合；无匹配节点时返回空列表（空安全）
     */
    public static <T> List<T> filter(
            List<T> roots,
            java.util.function.Predicate<T> predicate,
            Function<T, List<T>> childrenGetter,
            BiConsumer<T, List<T>> childrenSetter
    ) {
        if (roots == null || roots.isEmpty()) {
            return Collections.emptyList();
        }
        Objects.requireNonNull(predicate, "predicate 断言函数不能为空");
        Objects.requireNonNull(childrenGetter, "childrenGetter 提取函数不能为空");
        Objects.requireNonNull(childrenSetter, "childrenSetter 回写函数不能为空");

        List<T> filteredRoots = new ArrayList<>();
        IdentityHashMap<T, Boolean> visiting = new IdentityHashMap<>();
        for (T root : roots) {
            T filteredNode = filterNode(root, predicate, childrenGetter, childrenSetter, visiting);
            if (filteredNode != null) {
                filteredRoots.add(filteredNode);
            }
        }
        return filteredRoots;
    }

    private static <T> T filterNode(
            T node,
            java.util.function.Predicate<T> predicate,
            Function<T, List<T>> childrenGetter,
            BiConsumer<T, List<T>> childrenSetter,
            IdentityHashMap<T, Boolean> visiting
    ) {
        if (node == null || visiting.put(node, Boolean.TRUE) != null) {
            return null;
        }
        try {
            List<T> rawChildren = childrenGetter.apply(node);
            List<T> matchedChildren = new ArrayList<>();
            if (rawChildren != null && !rawChildren.isEmpty()) {
                for (T child : rawChildren) {
                    T matchedChild = filterNode(child, predicate, childrenGetter, childrenSetter, visiting);
                    if (matchedChild != null) {
                        matchedChildren.add(matchedChild);
                    }
                }
            }

            boolean selfMatches = predicate.test(node);
            if (selfMatches || !matchedChildren.isEmpty()) {
                childrenSetter.accept(node, matchedChildren);
                return node;
            }
            return null;
        } finally {
            visiting.remove(node);
        }
    }

    /**
     * 递归对树形/森林各层级节点按指定比较器排序（内置环路保护，支持不可变子节点列表安全副本排序）
     *
     * @param roots          根节点集合
     * @param comparator     节点排序比较器
     * @param childrenGetter 子节点提取函数
     * @param childrenSetter 子节点回写函数
     * @param <T>            节点实体类型
     * @return 排序后的新根节点列表；入参为空时返回空列表
     */
    public static <T> List<T> sort(
            List<T> roots,
            Comparator<? super T> comparator,
            Function<T, List<T>> childrenGetter,
            BiConsumer<T, List<T>> childrenSetter
    ) {
        if (roots == null || roots.isEmpty()) {
            return Collections.emptyList();
        }
        Objects.requireNonNull(comparator, "comparator 比较器不能为空");
        Objects.requireNonNull(childrenGetter, "childrenGetter 提取函数不能为空");
        Objects.requireNonNull(childrenSetter, "childrenSetter 回写函数不能为空");

        List<T> sortedRoots = new ArrayList<>(roots.size());
        for (T root : roots) {
            if (root != null) {
                sortedRoots.add(root);
            }
        }
        sortedRoots.sort(comparator);
        IdentityHashMap<T, Boolean> visited = new IdentityHashMap<>();
        for (T root : sortedRoots) {
            sortRecursive(root, comparator, childrenGetter, childrenSetter, visited);
        }
        return sortedRoots;
    }

    private static <T> void sortRecursive(
            T node,
            Comparator<? super T> comparator,
            Function<T, List<T>> childrenGetter,
            BiConsumer<T, List<T>> childrenSetter,
            IdentityHashMap<T, Boolean> visited
    ) {
        if (node == null || visited.put(node, Boolean.TRUE) != null) {
            return;
        }
        List<T> rawChildren = childrenGetter.apply(node);
        if (rawChildren == null || rawChildren.isEmpty()) {
            return;
        }
        List<T> sortedChildren = new ArrayList<>(rawChildren.size());
        for (T child : rawChildren) {
            if (child != null) {
                sortedChildren.add(child);
            }
        }
        sortedChildren.sort(comparator);
        childrenSetter.accept(node, sortedChildren);
        for (T child : sortedChildren) {
            sortRecursive(child, comparator, childrenGetter, childrenSetter, visited);
        }
    }

    /**
     * 将树形/森林嵌套结构反向展平为扁平列表（深度优先先序遍历，内置环路防卫杜绝 StackOverflowError）
     *
     * @param roots          根节点集合
     * @param childrenGetter 子节点提取函数
     * @param <T>            节点实体类型
     * @return 扁平化后的节点列表；入参为空时返回空列表（空安全）
     */
    public static <T> List<T> flatten(List<T> roots, Function<T, List<T>> childrenGetter) {
        if (roots == null || roots.isEmpty()) {
            return Collections.emptyList();
        }
        Objects.requireNonNull(childrenGetter, "childrenGetter 提取函数不能为空");
        List<T> result = new ArrayList<>();
        IdentityHashMap<T, Boolean> visited = new IdentityHashMap<>();
        for (T root : roots) {
            flattenRecursive(root, childrenGetter, result, visited);
        }
        return result;
    }

    /**
     * 将树形/森林结构按先序遍历（Pre-order DFS）深度展平为一维扁平列表（契约别名方法，等同于 {@link #flatten(List, Function)}）
     *
     * @param roots          根节点列表
     * @param childrenGetter 子节点集合提取函数
     * @param <T>            节点实体类型
     * @return 扁平化后的节点列表；入参为空时返回空列表（空安全）
     */
    public static <T> List<T> flattenTree(List<T> roots, Function<T, List<T>> childrenGetter) {
        return flatten(roots, childrenGetter);
    }

    private static <T> void flattenRecursive(
            T node,
            Function<T, List<T>> childrenGetter,
            List<T> result,
            IdentityHashMap<T, Boolean> visited
    ) {
        if (node == null || visited.put(node, Boolean.TRUE) != null) {
            return;
        }
        result.add(node);
        List<T> children = childrenGetter.apply(node);
        if (children != null && !children.isEmpty()) {
            for (T child : children) {
                flattenRecursive(child, childrenGetter, result, visited);
            }
        }
    }

    /**
     * 在树形/森林结构中寻找满足断言的首个目标节点，并返回从根节点到该目标的完整链路路径（面包屑导航，内置环路防卫）
     *
     * @param roots          根节点集合
     * @param predicate      目标节点匹配谓词
     * @param childrenGetter 子节点提取函数
     * @param <T>            节点实体类型
     * @return 从根节点到目标节点的路径列表（包含根节点与目标节点自身）；未找到时返回空列表（空安全）
     */
    public static <T> List<T> findPath(
            List<T> roots,
            java.util.function.Predicate<T> predicate,
            Function<T, List<T>> childrenGetter
    ) {
        if (roots == null || roots.isEmpty()) {
            return Collections.emptyList();
        }
        Objects.requireNonNull(predicate, "predicate 判定断言不能为空");
        Objects.requireNonNull(childrenGetter, "childrenGetter 提取函数不能为空");
        IdentityHashMap<T, Boolean> visiting = new IdentityHashMap<>();
        for (T root : roots) {
            List<T> path = new ArrayList<>();
            if (findPathRecursive(root, predicate, childrenGetter, path, visiting)) {
                return path;
            }
        }
        return Collections.emptyList();
    }

    private static <T> boolean findPathRecursive(
            T current,
            java.util.function.Predicate<T> predicate,
            Function<T, List<T>> childrenGetter,
            List<T> path,
            IdentityHashMap<T, Boolean> visiting
    ) {
        if (current == null || visiting.put(current, Boolean.TRUE) != null) {
            return false;
        }
        path.add(current);
        try {
            if (predicate.test(current)) {
                return true;
            }
            List<T> children = childrenGetter.apply(current);
            if (children != null && !children.isEmpty()) {
                for (T child : children) {
                    if (findPathRecursive(child, predicate, childrenGetter, path, visiting)) {
                        return true;
                    }
                }
            }
            path.remove(path.size() - 1);
            return false;
        } finally {
            visiting.remove(current);
        }
    }

    /**
     * 提取树形/森林结构中的所有叶子节点（即无子节点或子节点列表为空的终端节点，内置环路防卫）
     *
     * @param roots          根节点集合
     * @param childrenGetter 子节点提取函数
     * @param <T>            节点实体类型
     * @return 叶子节点集合；入参为空时返回空列表（空安全）
     */
    public static <T> List<T> getLeafNodes(List<T> roots, Function<T, List<T>> childrenGetter) {
        if (roots == null || roots.isEmpty()) {
            return Collections.emptyList();
        }
        Objects.requireNonNull(childrenGetter, "childrenGetter 提取函数不能为空");
        List<T> leaves = new ArrayList<>();
        IdentityHashMap<T, Boolean> visited = new IdentityHashMap<>();
        for (T root : roots) {
            getLeafNodesRecursive(root, childrenGetter, leaves, visited);
        }
        return leaves;
    }

    private static <T> void getLeafNodesRecursive(
            T node,
            Function<T, List<T>> childrenGetter,
            List<T> leaves,
            IdentityHashMap<T, Boolean> visited
    ) {
        if (node == null || visited.put(node, Boolean.TRUE) != null) {
            return;
        }
        List<T> children = childrenGetter.apply(node);
        if (children == null || children.isEmpty()) {
            leaves.add(node);
        } else {
            for (T child : children) {
                getLeafNodesRecursive(child, childrenGetter, leaves, visited);
            }
        }
    }
}
