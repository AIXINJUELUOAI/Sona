package app.sona.music

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Literal role names, shared by the editor, JSON files and floating lyric rendering. */
internal data class LyricFilterRules(val roles: List<String>) {
    private val rolePattern = roles.takeIf { it.isNotEmpty() }?.joinToString("|", transform = Regex::escape)
    private val credit = rolePattern?.let {
        Regex("^(?:[【\\[]\\s*)?(?:$it)(?:\\s*[/／、&+＆]\\s*(?:$it))*(?:\\s*[】\\]])?\\s*[:：].*$", RegexOption.IGNORE_CASE)
    }
    private val standalone = roles.map { it.lowercase(Locale.ROOT) }.toSet()
    private val englishBy = roles.filter { it.endsWith(" by", ignoreCase = true) }.takeIf { it.isNotEmpty() }?.let {
        Regex("^(?:${it.joinToString("|", transform = Regex::escape)})\\s+.+$", RegexOption.IGNORE_CASE)
    }

    fun matches(text: String): Boolean = credit?.matches(text) == true ||
        text.lowercase(Locale.ROOT) in standalone || englishBy?.matches(text) == true

    fun encode(): String = JSONObject().put("version", 1).put("roles", JSONArray(roles)).toString(2)

    companion object {
        const val MaxRoles = 500
        const val MaxRoleLength = 64
        const val MaxFileBytes = 128 * 1024
        val Default = create(("""
            作词|作詞|作曲|编曲|編曲|词曲|詞曲|词/曲|词|詞|曲
            制作人|製作人|制作|製作|配唱|配唱制作人|配唱制作|配唱製作人|配唱製作|配唱指导|配唱指導
            人声制作|人声编辑|人声录音|人聲製作|人聲編輯|人聲錄音|监制|監製|录音|录音室|录音师|录音工程师|錄音|錄音室|錄音師
            混音|混音师|混音工程师|混音師|母带|母带工程师|母带处理|母帶|和声|和声编写|和声编录|和聲
            演唱|歌手|联合出品|聯合出品|出品方|出品人|出品|发行|发行公司|發行
            企划|企劃|策划|总策划|总监制|音乐统筹|音乐监制|执行制作|制作统筹|项目统筹
            宣传|宣傳|宣传统筹|发行统筹|封面设计|视觉设计|文案|统筹|統籌|推广|推廣|营销|宣发|宣發
            版权|版权方|版权归属|版權|音乐制作|音乐发行|商务合作|商业合作|商务联系
            调教|調教|调音|調音|调校|調校|调声|調聲|人声调校|人声调教|演奏|乐器|樂器|弦乐编写|弦乐编曲|弦乐录音
            合声|合聲|和音|和声设计|和声演唱|和聲編寫|录音助理|混音助理|音频编辑|音樂製作|製作統籌
            曲绘|曲繪|绘画|繪畫|插画|插畫|封面|视频|視頻|动画|動畫|PV|MV|字幕|美术|美術|摄影|攝影
            lyric|lyrics|composer|arranger|producer|vocal|vocals|backing vocal|backing vocals
            written by|composed by|arranged by|produced by|recorded by|mixed by|mastered by
            vocal producer|vocal production|vocal producer by|vocal production by|vocal director|mixing|mastering|publisher|copyright|OP/SP|OP|SP
            guitar|acoustic guitar|electric guitar|bass|drums|piano|keyboard|strings|violin|cello|percussion|tuning
        """.trimIndent().split('|', '\n') + listOf("吉他", "木吉他", "电吉他", "貝斯", "贝斯", "鼓", "架子鼓", "钢琴", "鋼琴",
            "键盘", "鍵盤", "弦乐", "弦樂", "小提琴", "大提琴", "古筝", "二胡", "笛子", "萨克斯", "打击乐", "打擊樂")
            .flatMap { listOf(it, "${it}手", "${it}演奏", "${it}担当", "${it}擔當") }))

        fun create(roles: List<String>): LyricFilterRules {
            require(roles.size <= MaxRoles) { "最多保存 $MaxRoles 条规则" }
            val cleaned = roles.map(String::trim)
            require(cleaned.all { it.isNotBlank() && it.length <= MaxRoleLength && it.none { c -> c.isISOControl() || c == ':' || c == '：' } }) {
                "每条规则填写 1–$MaxRoleLength 个字的角色名，不包含冒号或换行"
            }
            return LyricFilterRules(cleaned.distinctBy { it.lowercase(Locale.ROOT) })
        }

        fun decode(raw: String): LyricFilterRules {
            val json = JSONObject(raw)
            require(json.optInt("version") == 1) { "不支持此规则文件版本" }
            val array = json.getJSONArray("roles")
            require(array.length() <= MaxRoles) { "最多导入 $MaxRoles 条规则" }
            return create(List(array.length()) { index ->
                require(array.get(index) is String) { "规则必须是角色名称" }
                array.getString(index)
            })
        }
    }
}
