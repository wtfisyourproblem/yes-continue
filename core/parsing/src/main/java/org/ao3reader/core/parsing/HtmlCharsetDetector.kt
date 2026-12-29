package org.ao3reader.core.parsing

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

internal object HtmlCharsetDetector {

    data class Result(
        val text: String,
        val charset: String,
        val source: String,
    )

    private val metaCharset = Regex(
        """<meta\b[^>]*?\bcharset\s*=\s*["']?\s*([A-Za-z0-9_.\-]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val xmlEncoding = Regex(
        """<\?xml\b[^>]*?\bencoding\s*=\s*["']([A-Za-z0-9_.\-]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val metaContentCharset = Regex(
        """<meta\b[^>]*?\bcontent\s*=\s*["'][^"']*?\bcharset\s*=\s*([A-Za-z0-9_.\-]+)""",
        RegexOption.IGNORE_CASE,
    )

    private val GB18030: Charset = Charset.forName("GB18030")
    private val BIG5: Charset = Charset.forName("Big5")
    private val WINDOWS_1252: Charset = Charset.forName("windows-1252")

    private val commonHan = buildSet {
        "的一是不了在人有我他这个们中来上大为和国地到以说时要就出会可也你对生能而子那得于着下自之年过发后作里用道行所然家种事成方多经么去法学如都同现当没动面起看定天分还进好小部其些主样理心她本前开但因只从想实日军者意无力它与长把机十民第公此已工使情明性知全三又关点正业外将两高间由问很最重并物手应战向头文体政美相见被利什二等产或新己制身果加西斯月话合回特代内信表化老给世位次度门任常先海通教儿原东声提立及比员解水名真论处走义各入几口认条平系气题活尔更别打女变四神总何电数安少报才结反受目太量再感建务做接必场件计管期市直德资命山金指克许统区保至队形社便空决治展马科司五基眼书非则听白却界达光放强即像难且权思王象完设式色路记南品住告类求据程北边死张该交规万取拉格望觉术领共确传师观清今切院让识候带导争运笑飞风步改收根干造言联持组每济车亲极林服快办议往元英士证近失转夫令准布始怎呢存未远叫台单影具罗字爱击流备兵连调深商算质团集百需价花党华城石级整府离况亚请技际约示复病息究线似官火断精满支视消越器容照须九增研写称企八功吗包片史委乎查轻易早曾除农找装广显吧阿李标谈吃图念六引历首医局突专费号尽另周较注语仅考落青随选列武红响虽推势参希古众构房半节土投某案黑维革划敌致陈律足态护七兴派孩验责营星够章音跟志底站严巴例防族供效续施留讲型料终答紧黄绝奇察母京段依批群项故按河米围江织害斗双境客纪采举杀攻父苏密低朝友诉止细愿千值仍男钱破网热助倒育属坐帝限船脸职速刻乐否刚威毛状率甚独球般普怕弹校苦创假久错承印晚兰试股拿脑预谁益阳若哪微尼继送急血惊伤素药适波夜省初喜卫源食险待述陆习置居劳财环排福纳欢雷警获模充负云停木游龙树疑层冷洲冲射略范竟句室异激汉村哈策演简卡罪判担州静退既衣您宗积余痛检差富灵协角占配征修皮挥胜降阶审沉坚善妈刘读啊超免压银买皇养伊怀执副乱抗犯追帮宣佛岁航优怪香著田铁控税左右份穿艺背阵草脚概恶块顿敢守酒岛托央户烈洋哥索胡款靠评版宝座释景顾弟登货互付伯慢欧换闻危忙核暗姐介坏讨丽良序升监临亮露永呼味野架域沙掉括舰鱼杂误湾吉减编楚肯测败屋跑梦散温困剑渐封救贵枪缺楼县尚毫移娘朋画班智亦耳恩短掌恐遗固席松秘谢鲁遇康虑幸均销钟诗藏赶剧票损忽巨炮旧端探湖录叶春乡附吸予礼港雨呀板庭妇归睛饭额含顺输摇招婚脱补谓督毒油疗旅泽材灭逐莫笔亡鲜词圣择寻厂睡博勒烟授诺伦岸奥唐卖俄炸载洛健堂旁宫喝借君禁阴园谋避抓荣姑孙逃牙束跳顶玉镇雪午练迫爷篇肉嘴馆遍凡础洞卷坦牛宁纸诸训私庄祖丝翻暴森塔默握戏隐熟骨访弱蒙歌店鬼软典欲萨伙遭盘爸扩盖弄雄稳忘亿刺拥徒姆杨齐赛趣曲刀床迎冰虚玩析窗醒妻透购替塞努休虎扬途侵刑绿兄迅套贸毕唯谷轮库迹尤竞街促延震弃甲伟麻川申缓潜闪售灯针哲络抵朱埃抱鼓植纯夏忍页杰筑折郑贝尊吴秀混臣雅振染盛怒舞圆搞狂措姓残秋培迷诚宽宇猛摆梅毁伸摩盟末乃悲拍丁赵硬麦蒋操耶阻订彩抽赞魔纷沿喊违妹浪汇币丰蓝殊献桌啦瓦莱援译夺汽烧距裁偏符勇触课敬哭懂墙召罚侠厅拜巧侧冒债融惯享戴童犹乘挂奖绍厚纵障讯涉彻刊丈爆乌役描洗玛患妙镜唱烦签仙彼弗症仿倾牌陷鸟轰咱菜闭奋庆撤泪茶疾缘播朗杜奶季丹狗尾仪偷奔珠虫驻岩"
            .forEach { add(it) }
    }

    private fun decodeStrict(bytes: ByteArray, offset: Int, charset: Charset): String? = runCatching {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
    }.getOrNull()

    private fun asciiHead(bytes: ByteArray, limit: Int): String {
        val end = minOf(bytes.size, limit)
        val chars = CharArray(end)
        for (i in 0 until end) {
            val value = bytes[i].toInt() and 0xFF
            chars[i] = if (value < 0x80) value.toChar() else ' '
        }
        return String(chars)
    }

    private fun declaredLabel(head: String): String? {
        metaCharset.find(head)?.let { return it.groupValues[1] }
        metaContentCharset.find(head)?.let { return it.groupValues[1] }
        xmlEncoding.find(head)?.let { return it.groupValues[1] }
        return null
    }

    private fun canonical(name: String): Charset? = when (name.trim().lowercase(Locale.ROOT)) {
        "utf-8", "utf8" -> Charsets.UTF_8
        "utf-16le", "utf16le", "utf-16be", "utf16be" ->
            if (name.lowercase(Locale.ROOT).endsWith("be")) Charsets.UTF_16BE else Charsets.UTF_16LE
        "gbk", "gb2312", "gb_2312-80", "gb18030", "x-gbk", "cp936", "ms936", "csgb2312" -> GB18030
        "big5", "big5-hkscs", "x-x-big5", "cp950" -> BIG5
        "windows-1252", "cp1252", "iso-8859-1", "iso8859-1", "latin1", "latin-1", "us-ascii", "ascii" ->
            WINDOWS_1252
        else -> runCatching { Charset.forName(name.trim()) }.getOrNull()
    }

    private fun sane(text: String): Boolean {
        if (text.isEmpty()) return false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\uFFFD' -> return false
                c == '\n' || c == '\r' || c == '\t' || c == '\u000C' -> Unit
                c < ' ' || c in '\u007F'..'\u009F' -> return false
                Character.isHighSurrogate(c) -> {
                    if (i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])) return false
                    i++
                }
                Character.isLowSurrogate(c) -> return false
            }
            i++
        }
        return true
    }

    private fun score(text: String): Double {
        var total = 0.0
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            total += when {
                cp == '\n'.code || cp == '\r'.code || cp == '\t'.code -> 1.0
                cp in 0x20..0x7E -> 2.0
                cp in 0x4E00..0x9FFF -> if (cp.toChar() in commonHan) 4.5 else 1.2
                cp in 0x3400..0x4DBF || cp in 0xF900..0xFAFF || cp in 0x20000..0x2FA1F -> 0.8
                cp in 0x3000..0x303F || cp in 0xFF00..0xFFEF -> 3.5
                cp in 0x3040..0x30FF || cp in 0xAC00..0xD7AF -> 3.0
                cp in 0x00A0..0x024F -> 1.2
                cp in 0x2000..0x206F -> 1.5
                cp > 0x7F -> -0.5
                else -> 0.0
            }
            i += Character.charCount(cp)
        }
        return total
    }

    fun detect(bytes: ByteArray): Result {
        require(bytes.isNotEmpty()) { "文件为空，无法导入。" }

        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            val text = decodeStrict(bytes, 3, Charsets.UTF_8)?.takeIf(::sane)
            if (text != null) return Result(text, "UTF-8", "BOM")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            val text = decodeStrict(bytes, 2, Charsets.UTF_16LE)?.takeIf(::sane)
            if (text != null) return Result(text, "UTF-16LE", "BOM")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            val text = decodeStrict(bytes, 2, Charsets.UTF_16BE)?.takeIf(::sane)
            if (text != null) return Result(text, "UTF-16BE", "BOM")
        }

        val head = asciiHead(bytes, 8192)
        val declaredRaw = declaredLabel(head)
        val declared = declaredRaw?.let(::canonical)

        if (declared != null) {
            val text = decodeStrict(bytes, 0, declared)?.takeIf(::sane)
            if (text != null) {
                return Result(text, displayName(declaredRaw, declared), "meta")
            }
        }

        val utf8 = decodeStrict(bytes, 0, Charsets.UTF_8)
        if (utf8 != null && sane(utf8)) {
            return Result(utf8, "UTF-8", if (declaredRaw != null) "fallback" else "utf8")
        }

        val candidates = listOf(GB18030, BIG5, WINDOWS_1252).mapNotNull { charset ->
            val text = decodeStrict(bytes, 0, charset)?.takeIf(::sane) ?: return@mapNotNull null
            charset to text
        }
        val best = candidates.maxByOrNull { (_, text) -> score(text) }
            ?: throw IllegalArgumentException("无法识别 HTML 文件的文字编码。")
        return Result(best.second, displayName(declaredRaw, best.first), "heuristic")
    }

    private fun displayName(raw: String?, charset: Charset): String = when {
        raw == null -> charset.name()
        raw.equals("gbk", true) || raw.equals("gb2312", true) -> "GB18030"
        else -> charset.name()
    }
}
