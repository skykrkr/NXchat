package com.namezx.nxchat.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.namezx.nxchat.data.LocationOptions
import java.text.Collator
import java.util.Locale

/**
 * 把设置的尺寸/颜色常量钉在设计规格上。
 *
 * 为什么要这条测试：设置面板的尺寸是固定的设计规格，后续改动里把 24dp 写成 20dp、
 * 把 #F9FAFB 写成 #E1E2EC，没人会肉眼发现；这里让每一个规格数值都有一条能红的断言。
 * 规格以 dp 为单位（1dp 按 1 规格单位记）。
 */
class SettingsMetricsTest {

    @Test
    fun geometry_matches_design_spec() {
        assertTrue("核对表不能是空的", SettingsBaselineGeometry.size >= 8)
        SettingsBaselineGeometry.forEach { check ->
            assertEquals(
                "「${check.item}」偏离设计规格：实际 ${check.actual}，规格 ${check.baseline}",
                check.baseline.toDouble(),
                check.actual.toDouble(),
                check.tolerance.toDouble(),
            )
        }
    }

    @Test
    fun colors_match_design_spec() {
        assertTrue("颜色核对表不能是空的", SettingsBaselineColors.size >= 8)
        SettingsBaselineColors.forEach { (item, actual, baseline) ->
            assertEquals("「$item」偏离设计规格", baseline, actual)
        }
    }

    /**
     * 抽屉高 = 屏高 − 64。以 1080×2340、密度 2.75（1dp = 2.75 设备px）的屏幕为例：
     * 屏高 850.9dp → 抽屉高 786.9dp ≈ 2164 设备px；规格基准 852 − 64 = 788dp。
     * 差的 1.1dp 来自屏高取整（2340/2.75 = 850.9），不是布局问题。
     */
    @Test
    fun sheet_height_follows_screen_height_minus_top_gap() {
        val screenHeightDp = 2340f / 2.75f
        val topGap = SettingsBaselineGeometry.first { it.item == "抽屉顶边距" }.actual
        val sheetHeightDp = screenHeightDp - topGap
        assertEquals("抽屉高（dp）", 786.9, sheetHeightDp.toDouble(), 0.2)

        val devicePx = sheetHeightDp * 2.75f
        assertEquals("抽屉高（设备px）应与规格 788dp（2167px）相差不超过 4px", 2167.0, devicePx.toDouble(), 4.0)
    }

    /** 顶边位置：64dp = 176 设备px（以 2.75px/dp 计）。 */
    @Test
    fun sheet_top_lands_on_176_device_px() {
        val topGap = SettingsBaselineGeometry.first { it.item == "抽屉顶边距" }.actual
        assertEquals(176.0, (topGap * 2.75f).toDouble(), 0.5)
    }

    /** 导航两项对半分：内容宽 345，减去 4 的项间距，每项 170.5dp = 469 设备px。 */
    @Test
    fun nav_items_split_content_width_evenly() {
        val itemWidth = SettingsBaselineGeometry.first { it.item.startsWith("导航项宽") }.actual
        val contentWidth = 393f - 24f * 2
        assertEquals(contentWidth.toDouble(), (itemWidth * 2 + 4f).toDouble(), 0.01)
        assertEquals(469.0, (itemWidth * 2.75f).toDouble(), 0.5)
    }

    /**
     * 圆角：控件令牌必须是 24（= 面板顶角），落地值是被短边夹到一半后的数。
     *
     * 为什么单独一条：百分比圆角（`percent = 50`）只能给出「满胶囊」，面板里就出现两套圆角观感；
     * 这条测试保证「令牌 24 / 选择条目 24 / 次要按钮 22 / 输入与主按钮 24 / 导航项 20」这几个数不再漂。
     */
    @Test
    fun corner_radius_token_and_rendered_values_are_pinned() {
        val byItem = SettingsBaselineGeometry.associate { it.item to it.actual }
        assertEquals("控件圆角令牌", 24f, byItem.getValue("控件圆角令牌（条目/输入/按钮共用）"), 0.01f)
        assertEquals("面板顶角与控件同一个数", 24f, byItem.getValue("顶圆角"), 0.01f)
        assertEquals("选择条目（56 高）渲染圆角", 24f, byItem.getValue("选择条目渲染圆角（56 高，24 令牌不夹取）"), 0.01f)
        assertEquals("次要按钮（44 高）渲染圆角", 22f, byItem.getValue("次要按钮渲染圆角（44 高被夹到半高）"), 0.01f)
        assertEquals("输入胶囊（52 高）渲染圆角", 24f, byItem.getValue("输入胶囊渲染圆角（52 高，24 令牌不夹取）"), 0.01f)
        assertEquals("主按钮（52 高）渲染圆角", 24f, byItem.getValue("主按钮渲染圆角（52 高，24 令牌不夹取）"), 0.01f)
        assertEquals("导航项（40 高）渲染圆角", 20f, byItem.getValue("导航项渲染圆角（40 高被夹到半高）"), 0.01f)
    }

    /**
     * 禁用态要「看得出来」：导入期间数据页三个次要按钮一起不可点（`enabled = !data.busy`），
     * 启用/禁用只能靠外观区分——只换文字色看不出正忙。
     * 禁用档整块降到 [MinorButtonDisabledAlpha]（只改绘制，尺寸与布局不动），启用后回到 1。
     */
    @Test
    fun minor_button_disabled_state_dims_visibly_and_restores() {
        assertEquals("启用态不透明", 1f, minorButtonAlpha(enabled = true), 0f)
        assertEquals("禁用态整块变淡", MinorButtonDisabledAlpha, minorButtonAlpha(enabled = false), 0f)
        assertTrue("变淡幅度要一眼看得出（不高于 0.5）", MinorButtonDisabledAlpha <= 0.5f)
        assertTrue("也不能淡到看不见字", MinorButtonDisabledAlpha >= 0.2f)
    }

    /**
     * 位置清单：三级数据必须与开源 `services/locationData.ts` 同量。
     *
     * 为什么钉住条数：省市表是「逐字照抄外部清单」得来的，少一条、多一条都意味着有人手改了表；
     * 条数变了要回到开源源码里重新抽，而不是在这里改数字。
     */
    @Test
    fun location_catalog_matches_open_source_counts() {
        assertEquals("国家/地区代码（regionCodes）", 249, LocationOptions.regionCodes.size)
        assertEquals("去重后仍是 249", 249, LocationOptions.regionCodes.distinct().size)
        assertEquals("省级行政区（provinceNames）", 34, LocationOptions.provinces.size)
        assertEquals("市级行政区（cityNames）", 392, LocationOptions.provinces.sumOf { LocationOptions.citiesOf(it.first).size })
    }

    /** 一级下拉：常用项置顶，总量仍是全量 249（常用只是排序便利，不能把清单做小）。 */
    @Test
    fun region_options_keep_common_first_and_full_list() {
        val options = LocationOptions.regionOptions
        assertEquals("一级下拉项数", 249, options.size)
        assertEquals("第一项是中国大陆", "CN", options.first().first)
        assertEquals("中国大陆的中文名", "中国", options.first().second)
        assertEquals(
            "常用 14 项按顺序排在最前",
            listOf("CN", "HK", "MO", "TW", "SG", "MY", "JP", "KR", "US", "CA", "GB", "DE", "FR", "AU"),
            options.take(14).map { it.first },
        )
        assertEquals("台港澳用固定叫法，不跟随 ICU 的「台湾 / 中国香港特别行政区」", "中国台湾", LocationOptions.regionLabel("TW"))
        assertEquals("不认识的国家代码回落代码本身", "ZZ", LocationOptions.regionLabel("ZZ"))
    }

    /**
     * 一级下拉的完整内容与顺序：249 个代码一个不少、一个不多，每个中文名与 regionLabel 一致；
     * 常用 14 项之后按中文名升序（与 Collator 同口径）。预取与惰性菜单都复用这份清单，顺序不能漂。
     */
    @Test
    fun region_options_keep_full_catalog_names_and_sorting() {
        val options = LocationOptions.regionOptions
        val ids = options.map { it.first }
        assertEquals("代码与全量清单一一对应", LocationOptions.regionCodes.toSet(), ids.toSet())
        assertEquals("没有重复代码", ids.size, ids.distinct().size)
        val common = listOf("CN", "HK", "MO", "TW", "SG", "MY", "JP", "KR", "US", "CA", "GB", "DE", "FR", "AU")
        assertEquals("常用 14 项按顺序排在最前", common, options.take(14).map { it.first })
        val rest = options.drop(14)
        assertTrue("常用项不再出现在后段", rest.none { it.first in common })
        val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
        for (i in 1 until rest.size) {
            assertTrue(
                "后段按中文名升序：${rest[i - 1].second} 应不晚于 ${rest[i].second}",
                collator.compare(rest[i - 1].second, rest[i].second) <= 0,
            )
        }
        options.forEach { (code, name) ->
            assertEquals("名称与 regionLabel 一致：$code", LocationOptions.regionLabel(code), name)
        }
    }

    /** 国家下拉的惰性列表以代码为 key：加上「不设置」的空串后也不能撞 key。 */
    @Test
    fun country_menu_option_ids_are_unique_for_lazy_keys() {
        val menuIds = listOf("") + LocationOptions.regionOptions.map { it.first }
        assertEquals("250 项 = 不设置 + 249 个国家/地区", 250, menuIds.size)
        assertEquals("key 全部唯一", 250, menuIds.distinct().size)
        assertTrue("首项是「不设置」的空串 id，后接中国大陆", menuIds.take(2) == listOf("", "CN"))
    }

    /** 预热只触发一次计算：后台算完后读到的缓存就是 regionOptions 本身，重复预热不重算、结果不变。 */
    @Test
    fun region_options_warmup_shares_the_single_cached_list() {
        LocationOptions.warmRegionOptions()
        // 预热走后台线程，调用线程不等它；这里最多等 10 秒让后台算完（正常是几十到几百毫秒）。
        val deadline = System.nanoTime() + 10_000_000_000L
        var cached = LocationOptions.cachedRegionOptions()
        while (cached == null && System.nanoTime() < deadline) {
            Thread.sleep(5)
            cached = LocationOptions.cachedRegionOptions()
        }
        assertNotNull("后台预热完成后应能读到现成的一级清单", cached)
        val options = LocationOptions.regionOptions
        assertSame("缓存与取值是同一份列表实例", options, cached)
        LocationOptions.warmRegionOptions()
        assertSame("重复预热不重算", options, LocationOptions.regionOptions)
        assertEquals("清单长度不变", 249, LocationOptions.regionOptions.size)
    }

    /** 二三级：省 → 市按「前两位相同」筛；港/澳在开源清单里没有市，所以不会出现第三级。 */
    @Test
    fun province_city_cascade_follows_open_source_prefix_rule() {
        assertEquals("北京市的市只有它自己", listOf("110100" to "北京市"), LocationOptions.citiesOf("110000"))
        assertEquals("广东省 21 个地级市", 21, LocationOptions.citiesOf("440000").size)
        assertTrue("东莞市在广东省下", LocationOptions.citiesOf("440000").any { it.second == "东莞市" })
        assertTrue("香港特别行政区没有市级项", LocationOptions.citiesOf("810000").isEmpty())
        assertTrue("澳门特别行政区没有市级项", LocationOptions.citiesOf("820000").isEmpty())
        assertEquals("省名", "黑龙江省", LocationOptions.provinceLabel("230000"))
        assertEquals("市名", "哈尔滨市", LocationOptions.cityLabel("230100"))
    }

    /** 老版本存两位省码（"11"），读的时候要补齐成六位；认不出的当没设置，不能让下拉留空。 */
    @Test
    fun legacy_two_digit_province_codes_are_normalized() {
        assertEquals("110000", LocationOptions.normalizeProvinceCode("11"))
        assertEquals("110000", LocationOptions.normalizeProvinceCode("110000"))
        assertEquals("空白串仍是空白串", "", LocationOptions.normalizeProvinceCode(""))
        assertEquals("认不出的代码按未设置处理", "", LocationOptions.normalizeProvinceCode("99"))
    }
}
