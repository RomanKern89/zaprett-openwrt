package io.github.romankern89.zaprett.engine

/**
 * tpws strategies for the non-root (SOCKS) mode. tpws works at the socket level, so only
 * segmentation-type tricks are possible here (split, disorder, OOB, TLS record split, HTTP header
 * tweaks); fake packets need root and nfqws. The set follows the methods zapret's blockcheck tries
 * for tpws, ordered from the most commonly working to the most aggressive.
 */
data class Strategy(
    val id: String,
    val args: List<String>,
    val name: Map<String, String>,
    val description: Map<String, String>,
) {
    fun name(lang: String): String = name[lang] ?: name.getValue("en")
    fun description(lang: String): String = description[lang] ?: description.getValue("en")
}

object Strategies {
    private fun s(id: String, args: String, ru: String, en: String, zh: String, dRu: String, dEn: String, dZh: String) =
        Strategy(id, args.split(' ').filter { it.isNotBlank() }, mapOf("ru" to ru, "en" to en, "zh" to zh), mapOf("ru" to dRu, "en" to dEn, "zh" to dZh))

    val all: List<Strategy> = listOf(
        s(
            "split-disorder", "--split-pos=1,midsld --disorder",
            "Разрез по имени + обратный порядок", "Split by name + disorder", "按域名分割 + 乱序",
            "Режет приветствие TLS в середине имени сайта и отправляет части в обратном порядке. Срабатывает у большинства провайдеров.",
            "Cuts the TLS hello in the middle of the site name and sends the parts in reverse order. Works with most providers.",
            "在网站名称中间切分 TLS 握手，并以相反顺序发送。适用于大多数运营商。",
        ),
        s(
            "tlsrec-split", "--tlsrec=sniext --split-pos=1,midsld",
            "Две записи TLS + разрез", "Two TLS records + split", "两个 TLS 记录 + 分割",
            "Делит приветствие TLS на две записи перед именем сайта и дополнительно режет пакет.",
            "Splits the TLS hello into two records before the site name and also cuts the packet.",
            "在网站名称之前把 TLS 握手拆成两条记录，并额外切分数据包。",
        ),
        s(
            "tlsrec-disorder", "--tlsrec=sniext+1 --split-pos=1,midsld --disorder",
            "Две записи TLS + обратный порядок", "Two TLS records + disorder", "两个 TLS 记录 + 乱序",
            "Сочетание разбивки на записи TLS и обратного порядка частей.",
            "TLS record split combined with reversed segment order.",
            "TLS 记录拆分与分段乱序相结合。",
        ),
        s(
            "split-oob", "--split-pos=1,midsld --oob",
            "Разрез + байт OOB", "Split + OOB byte", "分割 + OOB 字节",
            "После первой части отправляет срочный байт (OOB), который сбивает анализатор провайдера.",
            "Sends an urgent (OOB) byte after the first part, which confuses the provider's analyser.",
            "在第一部分之后发送紧急 (OOB) 字节，干扰运营商的分析器。",
        ),
        s(
            "disorder-host", "--split-pos=host+1 --disorder",
            "Разрез у начала имени", "Split at the host name", "在主机名处分割",
            "Режет пакет сразу после начала имени сайта, части уходят в обратном порядке.",
            "Cuts the packet right after the start of the site name, parts go in reverse order.",
            "在网站名称开头之后切分数据包，各部分以相反顺序发送。",
        ),
        s(
            "multisplit", "--split-pos=1,sniext+1,host+1,midsld-2,midsld,midsld+2,endhost-1 --disorder",
            "Мелкая нарезка", "Fine-grained split", "细粒度分割",
            "Режет приветствие TLS на много мелких частей. Помогает против более строгих фильтров.",
            "Cuts the TLS hello into many small parts. Helps against stricter filters.",
            "将 TLS 握手切成许多小块。可应对更严格的过滤。",
        ),
        s(
            "tlsrec-midsld", "--tlsrec=midsld --split-pos=midsld --disorder",
            "Запись TLS посередине имени", "TLS record in the middle of the name", "在域名中间拆分 TLS 记录",
            "Граница записи TLS и разрез приходятся на середину имени сайта.",
            "The TLS record boundary and the split fall in the middle of the site name.",
            "TLS 记录边界和分割点都位于网站名称的中间。",
        ),
        s(
            "oob-disorder", "--split-pos=midsld --oob --disorder",
            "OOB + обратный порядок", "OOB + disorder", "OOB + 乱序",
            "Срочный байт и обратный порядок частей вместе.",
            "Urgent byte and reversed segment order together.",
            "紧急字节与分段乱序结合使用。",
        ),
        s(
            "split-mss", "--split-pos=1,midsld --disorder --mss=88",
            "Обратный порядок + малый MSS", "Disorder + small MSS", "乱序 + 小 MSS",
            "Дополнительно просит сервер присылать ответ мелкими пакетами. Медленнее, но помогает против фильтров, следящих за ответом.",
            "Also asks the server to send the reply in small packets. Slower, but helps against filters watching the reply.",
            "额外要求服务器以小数据包发送响应。速度较慢，但可应对监视响应的过滤器。",
        ),
        s(
            "http-tweaks", "--split-pos=method+2,midsld --disorder --hostcase --methodeol",
            "Для старых сайтов (HTTP)", "For old sites (HTTP)", "适用于旧网站 (HTTP)",
            "Кроме разреза, меняет заголовок Host у незашифрованных сайтов (HTTP).",
            "Besides the split, alters the Host header of unencrypted (HTTP) sites.",
            "除分割外，还会修改未加密 (HTTP) 网站的 Host 头。",
        ),
    )

    const val DEFAULT_ID = "split-disorder"

    fun byId(id: String?): Strategy = all.firstOrNull { it.id == id } ?: all.first()
}
