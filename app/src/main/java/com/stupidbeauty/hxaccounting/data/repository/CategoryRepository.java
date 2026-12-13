package com.stupidbeauty.hxaccounting.data.repository;

import android.content.Context;
import androidx.lifecycle.LiveData;

import com.stupidbeauty.hxaccounting.data.dao.CategoryDao;
import com.stupidbeauty.hxaccounting.data.database.TaijiDatabase;
import com.stupidbeauty.hxaccounting.data.entity.Category;
import com.stupidbeauty.hxaccounting.data.entity.CategoryType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 分类数据仓库
 */
public class CategoryRepository {

    private final CategoryDao categoryDao;
    private final ExecutorService ioExecutor;
    private final Context appContext;

    public CategoryRepository(Context context) {
        this.appContext = context.getApplicationContext();
        TaijiDatabase db = TaijiDatabase.getInstance(context);
        this.categoryDao = db.categoryDao();
        this.ioExecutor = Executors.newSingleThreadExecutor();
    }

    public LiveData<List<Category>> getAllCategories() {
        return categoryDao.getAllCategories();
    }

    /**
     * 获取指定类型的分类。
     * 修复 #859882136239 + #859893432227：返回结果前自动检查数据库是否为空，
     * 如果为空则主动插入预置种子数据（与 TaijiDatabase.onCreate 一致），
     * 这样无需卸载重装也能让分类显示出来。
     */
    public LiveData<List<Category>> getByType(String type) {
        LiveData<List<Category>> source = categoryDao.getByType(type);
        // 在后台线程补齐缺失的系统分类（#962080251762）
        ioExecutor.execute(this::ensureSeedCategoriesComplete);
        return source;
    }

    public LiveData<List<Category>> getChildren(long parentId) {
        return categoryDao.getChildren(parentId);
    }

    public LiveData<Category> getCategoryById(long id) {
        return categoryDao.getCategoryById(id);
    }

    public void insert(Category category) {
        ioExecutor.execute(() -> categoryDao.insert(category));
    }

    public void update(Category category) {
        ioExecutor.execute(() -> categoryDao.update(category));
    }

    public void delete(Category category) {
        ioExecutor.execute(() -> categoryDao.delete(category));
    }

    /**
     * 插入预置种子分类数据。
     * 修复 #859893432227：
     * 之前一次性 insertAll 父+子分类，导致子分类的 parentId=0L 触发外键约束崩溃。
     * 现在分两步：先插父分类（Room 自动生成 id），再插子分类（parentId 用真实 id）。
     */
    /**
     * 补齐缺失的系统预置分类。
     *
     * <p>背景 #962080251762：旧逻辑只在「数据库完全没有系统分类」时才插入种子数据，
     * 导致老用户（库已存在）永远拿不到后续新增的预置分类（如「零食」）。
     * 卸载重装会丢数据，不可接受 —— 太极记账的核心特性就是数据不丢失。
     *
     * <p>本方法的行为：
     * <ul>
     *   <li>逐个检查预置清单，<b>只补缺失的</b>，已存在的完全不动
     *       （保留用户改过的名字、颜色、图标）</li>
     *   <li>父分类已存在时复用其真实 id，不会重复创建父分类</li>
     *   <li>只补「系统预置」那批固定分类，用户自建的分类不受影响</li>
     * </ul>
     *
     * <p>副作用说明：用户手动删除过的系统预置分类会被加回来。
     * 这是可接受的 —— 预置分类本就该齐全，且不影响任何已有流水数据。
     */
    private void ensureSeedCategoriesComplete() {
        List<Category> existing = categoryDao.getAllCategoriesSync();
        if (existing == null) {
            return;
        }
        // 父分类按名字索引（父分类 parent_id 为 null）
        java.util.Map<String, Category> parentByName = new java.util.HashMap<>();
        for (Category c : existing) {
            if (c.getParentId() == null && c.getName() != null) {
                parentByName.put(c.getName(), c);
            }
        }

        // 预置父分类清单：名称 / 图标 / 颜色 / 类型
        String[][] parentDefs = {
                {"餐饮", "restaurant", "#FF6B6B", "EXPENSE"},
                {"交通", "car", "#4ECDC4", "EXPENSE"},
                {"购物", "shopping", "#FFA07A", "EXPENSE"},
                {"居家", "home", "#95E1D3", "EXPENSE"},
                {"娱乐", "game", "#F38181", "EXPENSE"},
                {"医疗", "medical", "#AA96DA", "EXPENSE"},
                {"教育", "education", "#6C5CE7", "EXPENSE"},
                {"育儿", "baby", "#FDA7DF", "EXPENSE"},
                {"收入", "income", "#26DE81", "INCOME"},
                {"其他", "other", "#778CA3", "ALL"},
        };

        // 1) 先保证父分类齐全
        for (String[] def : parentDefs) {
            String name = def[0];
            if (parentByName.containsKey(name)) {
                continue;   // 已存在，保持原样不动
            }
            Category parent = new Category(name, CategoryType.valueOf(def[3]));
            parent.setIcon(def[1]);
            parent.setColor(def[2]);
            parent.setSystem(true);
            long newId = categoryDao.insert(parent);
            parent.setId(newId);
            parentByName.put(name, parent);
        }

        // 2) 再补齐子分类：父分类名 -> 子分类名 + 图标
        java.util.Map<String, String[][]> childDefs = new java.util.LinkedHashMap<>();
        childDefs.put("餐饮", new String[][]{
                {"早餐", "bread"}, {"午餐", "rice"}, {"晚餐", "noodles"},
                {"外卖", "takeout"}, {"奶茶", "tea"}, {"零食", "snack"}});
        childDefs.put("交通", new String[][]{
                {"公交地铁", "bus"}, {"打车", "taxi"}, {"加油", "fuel"}});
        childDefs.put("购物", new String[][]{
                {"日用", "daily"}, {"服饰", "clothing"}});
        childDefs.put("居家", new String[][]{
                {"房租", "rent"}, {"水电煤", "utility"}});

        for (java.util.Map.Entry<String, String[][]> entry : childDefs.entrySet()) {
            Category parent = parentByName.get(entry.getKey());
            if (parent == null) {
                continue;
            }
            for (String[] cd : entry.getValue()) {
                Category already = categoryDao.getByNameAndParentSync(cd[0], parent.getId());
                if (already != null) {
                    continue;   // 已存在，保持原样不动
                }
                categoryDao.insert(buildChild(cd[0], parent.getId(), cd[1]));
            }
        }
    }

    /**
     * 插入预置种子分类数据。
     * 修复 #859893432227：
     * 之前一次性 insertAll 父+子分类，导致子分类的 parentId=0L 触发外键约束崩溃。
     * 现在分两步：先插父分类（Room 自动生成 id），再插子分类（parentId 用真实 id）。
     */
    private void insertSeedCategories() {
        food.setSystem(true);

        Category transport = new Category("交通", CategoryType.EXPENSE);
        transport.setIcon("car");
        transport.setColor("#4ECDC4");
        transport.setSystem(true);

        Category shopping = new Category("购物", CategoryType.EXPENSE);
        shopping.setIcon("shopping");
        shopping.setColor("#FFA07A");
        shopping.setSystem(true);

        Category home = new Category("居家", CategoryType.EXPENSE);
        home.setIcon("home");
        home.setColor("#95E1D3");
        home.setSystem(true);

        Category entertainment = new Category("娱乐", CategoryType.EXPENSE);
        entertainment.setIcon("game");
        entertainment.setColor("#F38181");
        entertainment.setSystem(true);

        Category medical = new Category("医疗", CategoryType.EXPENSE);
        medical.setIcon("medical");
        medical.setColor("#AA96DA");
        medical.setSystem(true);

        Category education = new Category("教育", CategoryType.EXPENSE);
        education.setIcon("education");
        education.setColor("#6C5CE7");
        education.setSystem(true);

        Category parenting = new Category("育儿", CategoryType.EXPENSE);
        parenting.setIcon("baby");
        parenting.setColor("#FDA7DF");
        parenting.setSystem(true);

        Category income = new Category("收入", CategoryType.INCOME);
        income.setIcon("income");
        income.setColor("#26DE81");
        income.setSystem(true);

        Category other = new Category("其他", CategoryType.ALL);
        other.setIcon("other");
        other.setColor("#778CA3");
        other.setSystem(true);

        List<Category> parents = new ArrayList<>();
        parents.add(food);
        parents.add(transport);
        parents.add(shopping);
        parents.add(home);
        parents.add(entertainment);
        parents.add(medical);
        parents.add(education);
        parents.add(parenting);
        parents.add(income);
        parents.add(other);

        // ========== 第二步：插入所有父分类（让 Room 生成真实 id）==========
        for (Category parent : parents) {
            long newId = categoryDao.insert(parent);
            parent.setId(newId);
        }

        // ========== 第三步：定义并插入所有子分类（用真实的 parentId）==========
        List<Category> children = new ArrayList<>();
        children.add(buildChild("早餐", food.getId(), "bread"));
        children.add(buildChild("午餐", food.getId(), "rice"));
        children.add(buildChild("晚餐", food.getId(), "noodles"));
        children.add(buildChild("外卖", food.getId(), "takeout"));
        children.add(buildChild("奶茶", food.getId(), "tea"));
        children.add(buildChild("零食", food.getId(), "snack"));

        children.add(buildChild("公交地铁", transport.getId(), "bus"));
        children.add(buildChild("打车", transport.getId(), "taxi"));
        children.add(buildChild("加油", transport.getId(), "fuel"));

        children.add(buildChild("日用", shopping.getId(), "daily"));
        children.add(buildChild("服饰", shopping.getId(), "clothing"));

        children.add(buildChild("房租", home.getId(), "rent"));
        children.add(buildChild("水电煤", home.getId(), "utility"));

        categoryDao.insertAll(children);
    }

    private static Category buildChild(String name, long parentId, String icon) {
        Category child = new Category(name, CategoryType.EXPENSE);
        child.setParentId(parentId);
        child.setIcon(icon);
        child.setSystem(true);
        return child;
    }
}