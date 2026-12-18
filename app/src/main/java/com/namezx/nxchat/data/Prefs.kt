package com.namezx.nxchat.data

import android.content.Context
import java.text.Collator
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.runtime.mutableStateOf
import com.namezx.nxchat.ui.settings.SettingsPrompts

/**
 * 默认模型，也是当前分发型唯一允许请求的模型。
 * 与 net 层 MODEL_FLASH 同一个取值；这里单独写一份，是为了让数据层不反过来依赖网络层。
 *
 * 为什么只有 flash：deepseek-v4-pro 在带 `latest_reminder` 时服务端一律 400（Anthropic 与 Chat 都拒），
 * 在限制解除前，分发型界面不再提供 v4-pro 选项，所有请求一律用 flash。
 * 这是暂时下架而不是永久删除：底层 net 层的 v4-pro 回退/保护代码保留，
 * 恢复时把模型名加回 [RELEASE_MODELS] 即可。
 */
private const val DEFAULT_MODEL = "deepseek-flash"

/** 当前分发型允许的模型清单：设置页选项与 [releaseModel] 归一化共用这一份。 */
internal val RELEASE_MODELS: List<String> = listOf(DEFAULT_MODEL)

/**
 * 把存储值归一化成当前分发型允许的模型：只接受 [RELEASE_MODELS] 里的字面量，
 * 其余（null、空白、老版本存下的 `deepseek-v4-pro`、其它未知值）一律回落 [DEFAULT_MODEL]。
 * 读写口与启动迁移共用这一个纯函数，避免三处各写一套回落规则。
 */
internal fun releaseModel(stored: String?): String =
    if (stored != null && stored in RELEASE_MODELS) stored else DEFAULT_MODEL

/**
 * 主题模式。
 *
 * 默认 [FOLLOW_SYSTEM]：跟着系统走，用户不该为了某个固定主题再手动选一次。
 * 另外两项是显式覆盖，给「系统深色但想用浅色」这类场景留出口。
 */
enum class ThemeMode(val key: String) {
    FOLLOW_SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
}

/**
 * 消息区字号档位：小 / 标准 / 大。
 *
 * 为什么用「档位」而不是一个连续滑块：官方调字号是**把整屏的 density 换掉**（设计约定），
 * 所以整屏等比放大，
 * 输入条、设置页跟着一起变。本应用只放大消息区（正文与思考正文），整屏不变形，档位就够用，
 * 而且比滑块更能保证「每一档都看过」。
 *
 * [factor] 乘在**字号与行高**上（`ui/theme/Typography.kt` 的 `MdStyles`），其余尺寸不动：
 * 行高不跟着缩放时，大字档会挤成两层糊在一起。
 */
enum class FontScale(val key: String, val factor: Float) {
    SMALL("small", 0.85f),
    STANDARD("standard", 1f),
    LARGE("large", 1.15f),
}

/**
 * 界面语言。取值照开源 chat（`services/settings.ts:5` 的 `Locale = 'zh-CN' | 'en-US'`）。
 *
 * 为什么用带 key 的枚举而不是直接存字符串：键名与官方一致（`zh-CN` / `en-US`），
 * 读写两端不可能拼错；默认取 `zh-CN`，因为开源 chat 是按浏览器语言猜的
 * （`isChineseBrowser()`），本应用的界面文案目前只有中文，猜错不如给中文。
 */
enum class AppLanguage(val key: String) {
    ZH_CN("zh-CN"),
    EN_US("en-US"),
}

/**
 * 朗读音色：**只存接口给的那个字符串**，不在数据层再建一份枚举。
 *
 * 值域的唯一事实源是 `net/TtsVoice`（`stella` / `tide`，它同时带着请求体的 `voice_id` 与下拉文案）：
 * 音色 id 是语音接口的契约，属于请求定义那一层。这里若再留一份枚举，将来加第三个音色时
 * 两边漏改一边，请求就会静默回落成 stella——用户选了新音色，听到的还是海星。
 * 读到不认识的值由读取口 `net.TtsVoice.fromId` 校正（回落默认），本层不做判断。
 */
private const val DEFAULT_TTS_VOICE = "stella"

/**
 * 「位置信息」的可选值：**国家/地区 → 省 → 市** 三级，选完上一级才出现下一级。
 *
 * 为什么是手选而不是申请定位权限：开源 chat 的位置信息是**用户自己选的**地区
 * （`components/settings/SettingsDialog.tsx:331-393` 的三段下拉），用途是把「城市」塞进
 * 每次请求的「最新提醒」里（`services/chat/latestReminder.ts:19-30`：日期、星期、城市、平台、语言），
 * 让模型知道当地时区与地理上下文。它从来不是浏览器定位权限，所以这里照抄「手选」，
 * 也就没有「要开定位权限」这件事——不给用户加一个他没要求过的权限。
 *
 * 取值**逐字取自开源 `services/locationData.ts`**（249 个国家/地区代码、34 个省级行政区、
 * 392 个市），不补、不改、不排序重排数据源；改一个字，注入模型的地区名就和上游清单不一样了。
 * 三张表用「code=名称」的常量串存放，是为了让 392 个市不至于变成 400 行模板代码——
 * 数据还是一行一条，diff 里能逐条看。
 */
object LocationOptions {

    private const val REGION_CODES_RAW =
        "AD, AE, AF, AG, AI, AL, AM, AO, AQ, AR, AS, AT, AU, AW, AX, AZ, BA, BB, BD, BE, BF, BG, BH, BI, BJ, BL, BM, BN, BO, BQ, BR, BS, BT, BV, BW, BY, BZ, CA, CC, CD, " +
        "CF, CG, CH, CI, CK, CL, CM, CN, CO, CR, CU, CV, CW, CX, CY, CZ, DE, DJ, DK, DM, DO, DZ, EC, EE, EG, EH, ER, ES, ET, FI, FJ, FK, FM, FO, FR, GA, GB, GD, GE, GF, " +
        "GG, GH, GI, GL, GM, GN, GP, GQ, GR, GS, GT, GU, GW, GY, HK, HM, HN, HR, HT, HU, ID, IE, IL, IM, IN, IO, IQ, IR, IS, IT, JE, JM, JO, JP, KE, KG, KH, KI, KM, KN, " +
        "KP, KR, KW, KY, KZ, LA, LB, LC, LI, LK, LR, LS, LT, LU, LV, LY, MA, MC, MD, ME, MF, MG, MH, MK, ML, MM, MN, MO, MP, MQ, MR, MS, MT, MU, MV, MW, MX, MY, MZ, NA, " +
        "NC, NE, NF, NG, NI, NL, NO, NP, NR, NU, NZ, OM, PA, PE, PF, PG, PH, PK, PL, PM, PN, PR, PS, PT, PW, PY, QA, RE, RO, RS, RU, RW, SA, SB, SC, SD, SE, SG, SH, SI, " +
        "SJ, SK, SL, SM, SN, SO, SR, SS, ST, SV, SX, SY, SZ, TC, TD, TF, TG, TH, TJ, TK, TL, TM, TN, TO, TR, TT, TV, TW, TZ, UA, UG, UM, US, UY, UZ, VA, VC, VE, VG, VI, " +
        "VN, VU, WF, WS, YE, YT, ZA, ZM, ZW"

    /**
     * 常用项：中国用户在手机上真正会选的几个，在下拉里排最前，省得在 249 项里翻。
     * 这只是**排序上的便利**，不是清单本身——一级下拉里后面仍然跟全量 249 项。
     */
    val commonRegions: List<String> = listOf(
        "CN", "HK", "MO", "TW", "SG", "MY", "JP", "KR", "US", "CA", "GB", "DE", "FR", "AU",
    )

    /**
     * 台港澳的固定叫法：ICU 把 TW 显示成「台湾」、HK 显示成「中国香港特别行政区」，
     * 开源同样用覆盖表写死（`locationData.ts` 的 `regionNameOverrides['zh-CN']`），照抄。
     */
    private val regionNameOverrides: Map<String, String> = mapOf(
        "TW" to "中国台湾",
        "HK" to "中国香港",
        "MO" to "中国澳门",
    )

    /** 国家/地区的两位代码，顺序与开源一致（字母序）。 */
    val regionCodes: List<String> = REGION_CODES_RAW.split(", ")

    /** 认不认识这个代码的快速判断：JDK/Android 对不认识的代码会返回「未知地区」而不是空串。 */
    private val regionCodeSet: Set<String> = regionCodes.toSet()

    /**
     * 国家/地区名：运行时用 [java.util.Locale.getDisplayCountry] 取中文名，
     * 与开源用 `Intl.DisplayNames(zh-CN, 'region')` 是同一个办法——
     * 249 个国名手写一遍必然拼错，而且新增/更名的地区没人会回来改表。
     *
     * 只对清单内的代码取名：`Locale("", "ZZ")` 会得到「未知地区」，比原样显示代码更没信息量。
     */
    fun regionLabel(code: String): String {
        if (code.isEmpty()) return ""
        regionNameOverrides[code]?.let { return it }
        if (code !in regionCodeSet) return code
        // 只有国家字段的 Locale 就够取名：Locale("", "CN").getDisplayCountry(zh-CN) == "中国"
        return Locale("", code).getDisplayCountry(Locale.SIMPLIFIED_CHINESE).ifBlank { code }
    }

    /**
     * 一级下拉的全部选项：常用 14 项置顶，其余按中文名排序（开源也按本地化名字排）。
     * 首次取值要读 249 个地区的系统本地化名并排序，计算只做一次，结果由进程内缓存持有。
     */
    private val regionOptionsLazy: Lazy<List<Pair<String, String>>> = lazy { buildRegionOptions() }

    /** 一级下拉的全部选项：常用 14 项置顶，其余按中文名排序（开源也按本地化名字排）。 */
    val regionOptions: List<Pair<String, String>> get() = regionOptionsLazy.value

    private fun buildRegionOptions(): List<Pair<String, String>> {
        val common = commonRegions.map { it to regionLabel(it) }
        val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
        val rest = regionCodes
            .filterNot { it in commonRegions }
            .map { it to regionLabel(it) }
            .sortedWith { a, b -> collator.compare(a.second, b.second) }
        return common + rest
    }

    /**
     * 已经算好的一级下拉选项；后台预热还没完成时是 null。
     * 界面先读这里，拿不到就转到后台线程算，主线程不为了这份清单去等本地化名加载与排序。
     */
    fun cachedRegionOptions(): List<Pair<String, String>>? =
        if (regionOptionsLazy.isInitialized()) regionOptionsLazy.value else null

    private val regionWarmupStarted = AtomicBoolean(false)

    /**
     * 在后台线程开始算一级下拉选项，幂等，调用线程立即返回；计算仍只发生一次。
     * App 启动时调用，打开设置页时清单通常已经就绪，首次展开不再现算。
     */
    fun warmRegionOptions() {
        if (regionOptionsLazy.isInitialized()) return
        if (!regionWarmupStarted.compareAndSet(false, true)) return
        Thread({ regionOptionsLazy.value }, "location-region-warmup").apply {
            isDaemon = true
            start()
        }
    }

    private const val PROVINCES_RAW =
        "110000=北京市;120000=天津市;130000=河北省;140000=山西省;150000=内蒙古自治区;210000=辽宁省;" +
        "220000=吉林省;230000=黑龙江省;310000=上海市;320000=江苏省;330000=浙江省;340000=安徽省;" +
        "350000=福建省;360000=江西省;370000=山东省;410000=河南省;420000=湖北省;430000=湖南省;" +
        "440000=广东省;450000=广西壮族自治区;460000=海南省;500000=重庆市;510000=四川省;520000=贵州省;" +
        "530000=云南省;540000=西藏自治区;610000=陕西省;620000=甘肃省;630000=青海省;640000=宁夏回族自治区;" +
        "650000=新疆维吾尔自治区;710000=台湾省;810000=香港特别行政区;820000=澳门特别行政区;"

    private const val CITIES_RAW =
        "110100=北京市;120100=天津市;130100=石家庄市;130200=唐山市;130300=秦皇岛市;130400=邯郸市;" +
        "130500=邢台市;130600=保定市;130700=张家口市;130800=承德市;130900=沧州市;131000=廊坊市;" +
        "131100=衡水市;140100=太原市;140200=大同市;140300=阳泉市;140400=长治市;140500=晋城市;" +
        "140600=朔州市;140700=晋中市;140800=运城市;140900=忻州市;141000=临汾市;141100=吕梁市;" +
        "150100=呼和浩特市;150200=包头市;150300=乌海市;150400=赤峰市;150500=通辽市;150600=鄂尔多斯市;" +
        "150700=呼伦贝尔市;150800=巴彦淖尔市;150900=乌兰察布市;152200=兴安盟;152500=锡林郭勒盟;152900=阿拉善盟;" +
        "210100=沈阳市;210200=大连市;210300=鞍山市;210400=抚顺市;210500=本溪市;210600=丹东市;" +
        "210700=锦州市;210800=营口市;210900=阜新市;211000=辽阳市;211100=盘锦市;211200=铁岭市;" +
        "211300=朝阳市;211400=葫芦岛市;220100=长春市;220200=吉林市;220300=四平市;220400=辽源市;" +
        "220500=通化市;220600=白山市;220700=松原市;220800=白城市;222400=延边朝鲜族自治州;230100=哈尔滨市;" +
        "230200=齐齐哈尔市;230300=鸡西市;230400=鹤岗市;230500=双鸭山市;230600=大庆市;230700=伊春市;" +
        "230800=佳木斯市;230900=七台河市;231000=牡丹江市;231100=黑河市;231200=绥化市;232700=大兴安岭地区;" +
        "310100=上海市;320100=南京市;320200=无锡市;320300=徐州市;320400=常州市;320500=苏州市;" +
        "320600=南通市;320700=连云港市;320800=淮安市;320900=盐城市;321000=扬州市;321100=镇江市;" +
        "321200=泰州市;321300=宿迁市;330100=杭州市;330200=宁波市;330300=温州市;330400=嘉兴市;" +
        "330500=湖州市;330600=绍兴市;330700=金华市;330800=衢州市;330900=舟山市;331000=台州市;" +
        "331100=丽水市;340100=合肥市;340200=芜湖市;340300=蚌埠市;340400=淮南市;340500=马鞍山市;" +
        "340600=淮北市;340700=铜陵市;340800=安庆市;341000=黄山市;341100=滁州市;341200=阜阳市;" +
        "341300=宿州市;341500=六安市;341600=亳州市;341700=池州市;341800=宣城市;350100=福州市;" +
        "350200=厦门市;350300=莆田市;350400=三明市;350500=泉州市;350600=漳州市;350700=南平市;" +
        "350800=龙岩市;350900=宁德市;360100=南昌市;360200=景德镇市;360300=萍乡市;360400=九江市;" +
        "360500=新余市;360600=鹰潭市;360700=赣州市;360800=吉安市;360900=宜春市;361000=抚州市;" +
        "361100=上饶市;370100=济南市;370200=青岛市;370300=淄博市;370400=枣庄市;370500=东营市;" +
        "370600=烟台市;370700=潍坊市;370800=济宁市;370900=泰安市;371000=威海市;371100=日照市;" +
        "371300=临沂市;371400=德州市;371500=聊城市;371600=滨州市;371700=菏泽市;410100=郑州市;" +
        "410200=开封市;410300=洛阳市;410400=平顶山市;410500=安阳市;410600=鹤壁市;410700=新乡市;" +
        "410800=焦作市;410900=濮阳市;411000=许昌市;411100=漯河市;411200=三门峡市;411300=南阳市;" +
        "411400=商丘市;411500=信阳市;411600=周口市;411700=驻马店市;419001=济源市;420100=武汉市;" +
        "420200=黄石市;420300=十堰市;420500=宜昌市;420600=襄阳市;420700=鄂州市;420800=荆门市;" +
        "420900=孝感市;421000=荆州市;421100=黄冈市;421200=咸宁市;421300=随州市;422800=恩施土家族苗族自治州;" +
        "429004=仙桃市;429005=潜江市;429006=天门市;429021=神农架林区;430100=长沙市;430200=株洲市;" +
        "430300=湘潭市;430400=衡阳市;430500=邵阳市;430600=岳阳市;430700=常德市;430800=张家界市;" +
        "430900=益阳市;431000=郴州市;431100=永州市;431200=怀化市;431300=娄底市;433100=湘西土家族苗族自治州;" +
        "440100=广州市;440200=韶关市;440300=深圳市;440400=珠海市;440500=汕头市;440600=佛山市;" +
        "440700=江门市;440800=湛江市;440900=茂名市;441200=肇庆市;441300=惠州市;441400=梅州市;" +
        "441500=汕尾市;441600=河源市;441700=阳江市;441800=清远市;441900=东莞市;442000=中山市;" +
        "445100=潮州市;445200=揭阳市;445300=云浮市;450100=南宁市;450200=柳州市;450300=桂林市;" +
        "450400=梧州市;450500=北海市;450600=防城港市;450700=钦州市;450800=贵港市;450900=玉林市;" +
        "451000=百色市;451100=贺州市;451200=河池市;451300=来宾市;451400=崇左市;460100=海口市;" +
        "460200=三亚市;460300=三沙市;460400=儋州市;469001=五指山市;469002=琼海市;469005=文昌市;" +
        "469006=万宁市;469007=东方市;469021=定安县;469022=屯昌县;469023=澄迈县;469024=临高县;" +
        "469025=白沙黎族自治县;469026=昌江黎族自治县;469027=乐东黎族自治县;469028=陵水黎族自治县;469029=保亭黎族苗族自治县;469030=琼中黎族苗族自治县;" +
        "500100=重庆市;510100=成都市;510300=自贡市;510400=攀枝花市;510500=泸州市;510600=德阳市;" +
        "510700=绵阳市;510800=广元市;510900=遂宁市;511000=内江市;511100=乐山市;511300=南充市;" +
        "511400=眉山市;511500=宜宾市;511600=广安市;511700=达州市;511800=雅安市;511900=巴中市;" +
        "512000=资阳市;513200=阿坝藏族羌族自治州;513300=甘孜藏族自治州;513400=凉山彝族自治州;520100=贵阳市;520200=六盘水市;" +
        "520300=遵义市;520400=安顺市;520500=毕节市;520600=铜仁市;522300=黔西南布依族苗族自治州;522600=黔东南苗族侗族自治州;" +
        "522700=黔南布依族苗族自治州;530100=昆明市;530300=曲靖市;530400=玉溪市;530500=保山市;530600=昭通市;" +
        "530700=丽江市;530800=普洱市;530900=临沧市;532300=楚雄彝族自治州;532500=红河哈尼族彝族自治州;532600=文山壮族苗族自治州;" +
        "532800=西双版纳傣族自治州;532900=大理白族自治州;533100=德宏傣族景颇族自治州;533300=怒江傈僳族自治州;533400=迪庆藏族自治州;540100=拉萨市;" +
        "540200=日喀则市;540300=昌都市;540400=林芝市;540500=山南市;540600=那曲市;542500=阿里地区;" +
        "610100=西安市;610200=铜川市;610300=宝鸡市;610400=咸阳市;610500=渭南市;610600=延安市;" +
        "610700=汉中市;610800=榆林市;610900=安康市;611000=商洛市;620100=兰州市;620200=嘉峪关市;" +
        "620300=金昌市;620400=白银市;620500=天水市;620600=武威市;620700=张掖市;620800=平凉市;" +
        "620900=酒泉市;621000=庆阳市;621100=定西市;621200=陇南市;622900=临夏回族自治州;623000=甘南藏族自治州;" +
        "630100=西宁市;630200=海东市;632200=海北藏族自治州;632300=黄南藏族自治州;632500=海南藏族自治州;632600=果洛藏族自治州;" +
        "632700=玉树藏族自治州;632800=海西蒙古族藏族自治州;640100=银川市;640200=石嘴山市;640300=吴忠市;640400=固原市;" +
        "640500=中卫市;650100=乌鲁木齐市;650200=克拉玛依市;650400=吐鲁番市;650500=哈密市;652300=昌吉回族自治州;" +
        "652700=博尔塔拉蒙古自治州;652800=巴音郭楞蒙古自治州;652900=阿克苏地区;653000=克孜勒苏柯尔克孜自治州;653100=喀什地区;653200=和田地区;" +
        "654000=伊犁哈萨克自治州;654200=塔城地区;654300=阿勒泰地区;659001=石河子市;659002=阿拉尔市;659003=图木舒克市;" +
        "659004=五家渠市;659005=北屯市;659006=铁门关市;659007=双河市;659008=可克达拉市;659009=昆玉市;" +
        "659010=胡杨河市;659011=新星市;659012=白杨市;659013=草湖市;710100=台北市;710200=高雄市;" +
        "710300=台南市;710400=台中市;710500=金门县;710600=南投县;710700=基隆市;710800=新竹市;" +
        "710900=嘉义市;711100=新北市;711200=宜兰县;711300=新竹县;711400=桃园市;711500=苗栗县;" +
        "711700=彰化县;711900=嘉义县;712100=云林县;712400=屏东县;712500=台东县;712600=花莲县;" +
        "712700=澎湖县;712800=连江县;"

    /** 省级行政区 34 项（含台港澳），逐字取自开源 `provinceNames`。 */
    val provinces: List<Pair<String, String>> by lazy { parseTable(PROVINCES_RAW) }

    /** 市级行政区 392 项，逐字取自开源 `cityNames`。 */
    private val cities: List<Pair<String, String>> by lazy { parseTable(CITIES_RAW) }

    /**
     * 某省下的市：按开源规则用「市码前两位＝省码前两位」筛（`location.ts:8-10`）。
     * 香港、澳门在开源清单里市数为 0，所以它们选中后不会出现第三级（与开源 `disabled={!province?.cities.length}` 同效）。
     */
    fun citiesOf(provinceCode: String): List<Pair<String, String>> =
        if (provinceCode.length < 2) emptyList()
        else cities.filter { it.first.startsWith(provinceCode.take(2)) }

    fun provinceLabel(code: String): String =
        provinces.firstOrNull { it.first == code }?.second ?: code

    fun cityLabel(code: String): String =
        cities.firstOrNull { it.first == code }?.second ?: code

    /**
     * 老版本存的是 GB/T 2260 **两位**省码（"11"），开源清单用**六位**（"110000"）。
     * 读的时候统一补齐成六位：界面与注入只认一种写法，历史值也不会让下拉变空。
     */
    fun normalizeProvinceCode(code: String): String = when {
        code.isEmpty() -> ""
        provinces.any { it.first == code } -> code
        else -> provinces.firstOrNull { it.first.startsWith(code) }?.first ?: ""
    }

    /** 把「code=名称;…」的常量串拆成有序表；只在这里拆一次，之后都走 lazy 缓存。 */
    private fun parseTable(raw: String): List<Pair<String, String>> =
        raw.split(';')
            .filter { it.isNotEmpty() }
            .map { entry ->
                val cut = entry.indexOf('=')
                entry.substring(0, cut) to entry.substring(cut + 1)
            }
}

/**
 * 主题模式的进程内可观察状态：设置页写、聊天页读。
 *
 * 为什么是 `mutableStateOf`（快照状态）而不是 `StateFlow`：写入发生在「选模式」的回调里，
 * 快照状态当帧就是新值，组合读到它就当场反弹重组、当帧换色；`StateFlow` 要走协程调度，
 * 界面至少晚一帧，还要在界面层管收集方的生命周期——三个取值的开关不值得多这一层。
 *
 * 为什么不持 Context：单测要能直接验「读它就是订阅、写它就让读取方失效」
 * （`ThemeModeObservableTest`），带 SharedPreferences 的实例在纯 JVM 单测里造不出来。
 */
internal object ThemeModeState {
    private val state = mutableStateOf(ThemeMode.FOLLOW_SYSTEM)

    /** 当前主题模式。组合里读一次就订阅：之后的任何写入都会让读过它的组合失效并重组。 */
    var mode: ThemeMode
        get() = state.value
        set(value) {
            state.value = value
        }

    /** 落盘值 → 枚举：只认 [ThemeMode.key] 那三个字面量，其余（含 null、脏数据）回落跟随系统。 */
    fun decode(raw: String?): ThemeMode = when (raw) {
        ThemeMode.LIGHT.key -> ThemeMode.LIGHT
        ThemeMode.DARK.key -> ThemeMode.DARK
        else -> ThemeMode.FOLLOW_SYSTEM
    }
}

/** 落盘值只读一次；此后以 [ThemeModeState] 为准（同一进程里多个 [Prefs] 实例共用这一份）。 */
private val ThemeModeLock = Any()

@Volatile
private var ThemeModeLoaded = false

/**
 * 字号档位的进程内可观察状态：设置页写、消息区读。
 *
 * 为什么与 [ThemeModeState] 同一套写法：读取方是 `ui/theme/Typography.kt` 里 `MdStyles` 的
 * getter（每条正文、每段思考都要读一次），必须当帧就拿到新值并让读过它的组合失效；
 * 走 `StateFlow` 要等一次协程调度，改字号还得再点一次才有反应。
 */
internal object FontScaleState {
    private val state = mutableStateOf(FontScale.STANDARD)

    var scale: FontScale
        get() = state.value
        set(value) {
            state.value = value
        }

    /** 落盘值 → 枚举：只认三个 key，其余（含 null、历史脏数据）回落标准。 */
    fun decode(raw: String?): FontScale =
        FontScale.values().firstOrNull { it.key == raw } ?: FontScale.STANDARD
}

private val FontScaleLock = Any()

@Volatile
private var FontScaleLoaded = false

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("chatdemo", Context.MODE_PRIVATE)

    init {
        // 在组合之外先把盘上的值装进快照状态：界面第一次组合读到的就是用户上次选的模式，
        // 而不是先按默认值画一帧再跳。
        ensureThemeModeLoaded()
        ensureFontScaleLoaded()
        migrateModelToRelease()
    }

    /**
     * 老设备/导入包可能存着已下架的模型名（如 `deepseek-v4-pro`）或空白：
     * 构造时一次性把盘上的值归一化，不在 getter 里产生副作用。
     * 读口 [model] 自己也做同样的归一化，所以即使这次迁移没跑到（或以后又写入脏值）也只会得到 flash。
     */
    private fun migrateModelToRelease() {
        if (!sp.contains("model")) return
        val stored = sp.getString("model", null)
        val normalized = releaseModel(stored)
        if (stored != normalized) sp.edit().putString("model", normalized).apply()
    }

    var apiKey: String
        get() = sp.getString("apiKey", "").orEmpty()
        set(value) = sp.edit().putString("apiKey", value).apply()

    /**
     * 主题模式：跟随系统 / 固定浅色 / 固定深色。
     *
     * 存字符串而不是枚举序号：将来加一项、调一次顺序，老用户的选择不会串到别的值上；
     * 读到不认识的值（历史脏数据）由 [ThemeModeState.decode] 回落 `FOLLOW_SYSTEM`，不抛异常也不留空。
     *
     * 值是进程内共享的快照状态（[ThemeModeState]），不是「每次读 SharedPreferences」：
     * 设置页写、聊天页读，两处是不同 [Prefs] 实例（各持 context）。只写盘的话聊天页不会重组，
     * 得等下次配置变化才换色——表现就是「只有跟随系统生效」。一份快照状态让读取方自动重组，
     * 写盘的语义不变。
     */
    var themeMode: ThemeMode
        get() {
            ensureThemeModeLoaded()
            return ThemeModeState.mode
        }
        set(value) {
            ThemeModeState.mode = value
            sp.edit().putString("themeMode", value.key).apply()
        }

    private fun ensureThemeModeLoaded() {
        if (ThemeModeLoaded) return
        synchronized(ThemeModeLock) {
            if (ThemeModeLoaded) return
            ThemeModeState.mode = ThemeModeState.decode(sp.getString("themeMode", null))
            ThemeModeLoaded = true
        }
    }

    /**
     * 消息区字号档位：小 / 标准 / 大，默认标准。
     *
     * 存 key 不存序号（同 [themeMode]）：将来插一档、调一次顺序，老用户的选择不会串到别的档位上。
     * 读取口先装一次盘，之后以 [FontScaleState] 为准——设置页与消息区是两个 [Prefs] 实例，
     * 只写盘的话消息区不会重组，表现就是「改完没反应」。
     */
    var fontScale: FontScale
        get() {
            ensureFontScaleLoaded()
            return FontScaleState.scale
        }
        set(value) {
            FontScaleState.scale = value
            sp.edit().putString("fontScale", value.key).apply()
        }

    private fun ensureFontScaleLoaded() {
        if (FontScaleLoaded) return
        synchronized(FontScaleLock) {
            if (FontScaleLoaded) return
            FontScaleState.scale = FontScaleState.decode(sp.getString("fontScale", null))
            FontScaleLoaded = true
        }
    }

    var thinking: Boolean
        get() = sp.getBoolean("thinking", true)
        set(value) = sp.edit().putBoolean("thinking", value).apply()

    /**
     * 「智能搜索」芯片：是否在请求体里声明 deepseek_web_search（上游 settings.ts:106
     * `search: read(KEYS.search) === 'true'`，默认关闭）。
     *
     * 为什么存在 Prefs 而不是只放在界面：请求体在 ViewModel 里拼，芯片状态在界面里；
     * 存一份到 Prefs，两处读同一个值，才不会出现「芯片点亮了但请求没带工具」这种静默不一致。
     */
    var search: Boolean
        get() = sp.getBoolean("search", false)
        set(value) = sp.edit().putBoolean("search", value).apply()

    /**
     * 选中的模型 ID：当前分发型只有 deepseek-flash。
     * 读写两端都过 [releaseModel] 归一化：老版本存下的 `deepseek-v4-pro`、空白或其它未知值
     * 读出来一律是 flash，写进去也只会落 flash（v4-pro 因服务端 latest_reminder 限制暂下架）；
     * 界面显示与实际请求都经这里取值，不会再发到 v4-pro。
     */
    var model: String
        get() = releaseModel(sp.getString("model", DEFAULT_MODEL))
        set(value) = sp.edit().putString("model", releaseModel(value)).apply()

    /**
     * 界面语言（键见 [AppLanguage]）。
     * 读到不认识的存储值（历史脏数据 / 别人写进去的）回落中文，不抛异常。
     */
    var language: AppLanguage
        get() = AppLanguage.values().firstOrNull { it.key == sp.getString("language", null) }
            ?: AppLanguage.ZH_CN
        set(value) = sp.edit().putString("language", value.key).apply()

    /** 朗读音色 id（默认 stella）。值域见 `net/TtsVoice`，这里只负责存取原值。 */
    var ttsVoice: String
        get() = sp.getString("ttsVoice", DEFAULT_TTS_VOICE).orEmpty().ifBlank { DEFAULT_TTS_VOICE }
        set(value) = sp.edit().putString("ttsVoice", value.ifBlank { DEFAULT_TTS_VOICE }).apply()

    /**
     * 自动朗读：回答一开始生成就朗读正文，默认关闭。
     *
     * 这是本机自定义行为（不改变手动点操作栏朗读按钮的入口）：
     * 默认关，避免用户没预期就出声（而且第一次用会连着放语音流量）。
     * 和 [ttsVoice] 分开存：一个「要不要读」、一个「用什么声音读」，关掉朗读不该把音色选择一起丢掉。
     */
    var ttsEnabled: Boolean
        get() = sp.getBoolean("ttsEnabled", false)
        set(value) = sp.edit().putBoolean("ttsEnabled", value).apply()

    /**
     * 位置信息一级：国家或地区代码（ISO 3166-1），空串＝用户没设置。
     *
     * 存「空串就是没设置」而不是给个默认地区：位置属于个人情况，
     * 默认替用户选一个等于把猜出来的地理上下文发给模型。
     */
    var locationRegion: String
        get() = sp.getString("locationRegion", "").orEmpty()
        set(value) = sp.edit().putString("locationRegion", value).apply()

    /**
     * 位置信息二级：省级行政区代码（六位，见 [LocationOptions.provinces]），空串＝不指定。
     * 只有中国大陆有这一级：其余地区按开源实现只记国家或地区一级（`location.ts:39-41`）。
     */
    var locationProvince: String
        get() = LocationOptions.normalizeProvinceCode(sp.getString("locationProvince", "").orEmpty())
        set(value) = sp.edit().putString("locationProvince", value).apply()

    /**
     * 位置信息三级：市级代码（六位，见 [LocationOptions.citiesOf]），空串＝不指定。
     *
     * 读取时做两次兜底，防止界面出现「选了这个省、却显示别的省的市」这种没法解释的状态：
     * 非中国大陆一律当空；市码与当前省码前两位不匹配也当空（换了省没清市的历史值）。
     */
    var locationCity: String
        get() {
            if (locationRegion != "CN") return ""
            val province = locationProvince
            if (province.isEmpty()) return ""
            val city = sp.getString("locationCity", "").orEmpty()
            return if (city.startsWith(province.take(2))) city else ""
        }
        set(value) = sp.edit().putString("locationCity", value).apply()

    /**
     * 注入「最新提醒」的位置名：**市 → 省 → 国家/地区**，取第一个有值的
     * （开源 `latestReminder.ts:6-16` 的 `locationName` 就是这个顺序）。
     */
    val locationLabel: String
        get() {
            val region = locationRegion
            if (region.isEmpty()) return ""
            if (region != "CN") return LocationOptions.regionLabel(region)
            val city = locationCity
            if (city.isNotEmpty()) return LocationOptions.cityLabel(city)
            val province = locationProvince
            return if (province.isEmpty()) {
                LocationOptions.regionLabel(region)
            } else {
                LocationOptions.provinceLabel(province)
            }
        }

    /**
     * 人格提示词：接在系统提示词后面一起发，只影响本机。
     * 空串＝不追加，读的时候不必再判 null，界面也不用处理两种「空」。
     */
    var personaPrompt: String
        get() = sp.getString("personaPrompt", "").orEmpty()
        set(value) = sp.edit().putString("personaPrompt", value).apply()

    /**
     * 系统提示词。默认＝上游那句（[SettingsPrompts.OFFICIAL_SYSTEM_PROMPT]）。
     *
     * 为什么默认返回上游原文，而不是「空串 + 读的时候回落到上游」：
     * 界面上这一栏是**预填**的（不是占位提示），于是「输入框是空的」只有一种含义——
     * 用户主动清空了它，也就是「真的不发 system」。老写法把两种空混成一种，
     * 「留空＝不发送」在数据层就做不到，只能在发送那一侧再猜一次。
     *
     * 判断「改没改过」用 `contains` 而不是「值等于官方那一句」：用户手打出一模一样的一句
     * 与从没动过在语义上没有区别，但少一层比较就少一处能写错的地方。
     */
    var systemPrompt: String
        get() = sp.getString("systemPrompt", null) ?: SettingsPrompts.OFFICIAL_SYSTEM_PROMPT
        set(value) = sp.edit().putString("systemPrompt", value).apply()

    /**
     * 是否关掉安全审核（对应官方请求体的 safety_check）。
     *
     * 键名与默认值都照搬开源前端（settings.ts 的 disableSafetyCheck，默认 false）：
     * 默认 false＝照官方带 safety_check，用户主动关掉才省去整个字段。
     * 存「关掉」而不是「开启」，是为了让默认值 false 就等于「什么都不改，跟官方一样」，
     * 新装用户和官方行为一致，不需要额外解释。
     */
    var disableSafetyCheck: Boolean
        get() = sp.getBoolean("disableSafetyCheck", false)
        set(value) = sp.edit().putBoolean("disableSafetyCheck", value).apply()
}
