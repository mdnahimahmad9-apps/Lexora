package com.lexora.app.engine

import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.ReadMode
import com.lexora.app.data.SmartProfile
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class SpeechSegment(
    val text: String,
    val isBangla: Boolean
)

data class ProcessedSpeech(
    val text: String,
    val isUrgentVip: Boolean,
    val isBanglaDominant: Boolean,
    val priorityScore: Int = 60,
    val categoryTag: String = "MESSAGE",
    val isSpotlight: Boolean = false,
    val extractedOtp: String = "",
    val extractedPhone: String = "",
    val extractedUrl: String = "",
    val isMeetingLink: Boolean = false,
    val segments: List<SpeechSegment> = emptyList(),
    val isScamRisk: Boolean = false
)

object AdvancedTextProcessor {

    private class AhoCorasickTrie(patterns: List<String>) {
        private class Node {
            val children = HashMap<Char, Node>(4)
            var fail: Node? = null
            val matchedIds = ArrayList<Int>(2)
        }

        private val root = Node()

        init {
            patterns.forEachIndexed { idx, raw ->
                val p = raw.trim().lowercase(Locale.ENGLISH)
                if (p.isNotEmpty()) {
                    var cur = root
                    for (ch in p) {
                        cur = cur.children.getOrPut(ch) { Node() }
                    }
                    cur.matchedIds.add(idx)
                }
            }
            val q = ArrayDeque<Node>()
            root.children.values.forEach { child ->
                child.fail = root
                q.addLast(child)
            }
            while (q.isNotEmpty()) {
                val u = q.removeFirst()
                u.children.forEach { (ch, v) ->
                    var f = u.fail
                    while (f != null && !f.children.containsKey(ch)) {
                        f = f.fail
                    }
                    v.fail = f?.children?.get(ch) ?: root
                    v.matchedIds.addAll(v.fail!!.matchedIds)
                    q.addLast(v)
                }
            }
        }

        fun findAllPatternIds(textLower: String): Set<Int> {
            val found = HashSet<Int>(8)
            var cur = root
            for (i in textLower.indices) {
                val ch = textLower[i]
                while (cur !== root && !cur.children.containsKey(ch)) {
                    cur = cur.fail ?: root
                }
                cur = cur.children[ch] ?: root
                if (cur.matchedIds.isNotEmpty()) {
                    found.addAll(cur.matchedIds)
                }
            }
            return found
        }
    }

    private val otpRegex = Regex(
        "\\b\\d{4,8}\\b.*(otp|code|pin|passcode|verification|ভেরিফিকেশন|কোড|পিন)|(otp|code|pin|passcode|verification|কোড|পিন).*\\b\\d{4,8}\\b",
        RegexOption.IGNORE_CASE
    )
    private val otpCodeExtractRegex = Regex("\\b(\\d{4,8})\\b")
    private val urlRegex = Regex("https?://\\S+|www\\.\\S+", RegexOption.IGNORE_CASE)
    private val ipUrlRegex = Regex("https?://\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?(?:/\\S*)?", RegexOption.IGNORE_CASE)
    private val punycodeRegex = Regex("https?://[^\\s/]*xn--", RegexOption.IGNORE_CASE)
    private val shortenerRegex = Regex(
        "https?://(?:bit\\.ly|tinyurl\\.com|cutt\\.ly|rb\\.gy|t\\.ly|is\\.gd|shorturl\\.at|goo\\.gl)/\\S+",
        RegexOption.IGNORE_CASE
    )
    private val hostExtractRegex = Regex("^https?://([^/:?#\\s]+)", RegexOption.IGNORE_CASE)
    private val meetingUrlRegex = Regex(
        "https?://(?:[\\w.-]*zoom\\.us|meet\\.google\\.com|teams\\.microsoft\\.com|teams\\.live\\.com)/\\S+",
        RegexOption.IGNORE_CASE
    )
    private val phoneExtractRegex = Regex("(?:\\+?8801\\d{9}|\\b01[3-9]\\d{8}\\b|\\+\\d{9,14})")
    private val markdownRegex = Regex("[*_~`<>|]+")
    private val emojiRegex = Regex("[\\p{So}\\p{Cn}]")
    private val banglaCharRegex = Regex("[\\u0980-\\u09FF]")
    private val letterRegex = Regex("[A-Za-z\\u0980-\\u09FF]")
    private val amountRegex = Regex("(?:Tk\\.?|BDT|৳)\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val banglaAmountRegex = Regex("([\\u09E6-\\u09EF,]+(?:\\.[\\u09E6-\\u09EF]{1,2})?)\\s*টাকা")
    private val balanceRegex = Regex("(?:balance|bal|ব্যালেন্স)\\s*(?:is|:)?\\s*(?:Tk\\.?|BDT|৳)?\\s*([\\d,\\u09E6-\\u09EF]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val trxIdRegex = Regex("(?:TrxID|TxnID|TxID|Transaction ID)\\s*[:#]?\\s*([A-Z0-9]{6,16})", RegexOption.IGNORE_CASE)
    private val digitSeqRegex = Regex("\\b\\d{6,14}\\b")
    private val multiSpaceRegex = Regex("\\s+")

    private val promoKeywords = listOf(
        "flash sale", "% off", "flat discount", "promo code", "coupon", "limited time offer",
        "shop now", "buy now", "mega deal", "free delivery", "win up to", "cashback offer",
        "ডিসকাউন্ট", "অফার", "ক্যাশব্যাক অফার", "ফ্ল্যাশ সেল", "বিজ্ঞাপন", "কুপন"
    )
    private val deliveryKeywords = listOf(
        "uber", "pathao", "foodpanda", "chaldal", "steadfast", "redx", "daraz", "parcel",
        "rider", "arriving", "arrived", "picked up", "out for delivery", "delivered",
        "চলে এসেছে", "পৌঁছে গেছে", "রাইডার", "পার্সেল"
    )
    private val meetingKeywords = listOf(
        "zoom", "google meet", "microsoft teams", "meeting", "webinar", "interview", "exam", "class",
        "মিটিং", "ক্লাস", "পরীক্ষা", "ইন্টারভিউ"
    )
    private val urgentKeywords = listOf(
        "urgent", "emergency", "ambulance", "hospital", "alert", "security", "password",
        "জরুরি", "অ্যালার্ট", "সতর্কতা"
    )
    private val financeSenders = listOf(
        "bkash", "nagad", "rocket", "upay", "cellfin", "tap", "dbbl", "brac bank", "city bank",
        "citytouch", "islami bank", "ebl", "eastern bank", "prime bank", "sonali bank", "ucb",
        "standard chartered", "desco", "dpdc", "wasa", "titas", "nesco", "polli bidyut",
        "বিকাশ", "নগদ", "রকেট", "উপায়", "সেলফিন", "রেমিট্যান্স",
        "received tk", "cash in", "cash out", "debited", "credited", "atm withdrawal", "টাকা"
    )
    private val scamTriggerPhrases = listOf(
        "account blocked", "account suspended", "verify your account", "claim your prize",
        "won lottery", "you have won", "free gift card", "share your pin", "tell me the otp",
        "send your otp", "update kyc", "kyc expired", "click here to claim",
        "পিন দিন", "ওটিপি দিন", "কোড দিন", "কোড শেয়ার করুন", "লটারি জিতেছেন",
        "পুরস্কার জিতেছেন", "একাউন্ট বন্ধ হয়ে যাবে", "ভেরিফাই করুন", "বোনাস ক্লেইম"
    )
    private val safeOtpDisclaimerPhrases = listOf(
        "do not share", "never share", "don't share", "confidential",
        "কাউকে বলবেন না", "শেয়ার করবেন না", "কাউকে দেবেন না", "গোপন রাখুন"
    )
    private val trustedOfficialDomains = setOf(
        "bkash.com", "nagad.com.bd", "dutchbanglabank.com", "bracbank.com",
        "citybankplc.com", "ebl.com.bd", "islamibankbd.com", "grameenphone.com",
        "robi.com.bd", "banglalink.net", "google.com", "zoom.us", "microsoft.com"
    )
    private val highRiskTlds = listOf(".xyz", ".top", ".tk", ".ml", ".ga", ".cf", ".gq", ".click", ".buzz", ".loan", ".win")
    private val spoofedBrandWords = listOf("bkash", "nagad", "rocket", "upay", "dbbl", "brac", "islami", "bank", "grameenphone", "nid")

    private val promoStart = 0
    private val deliveryStart = promoStart + promoKeywords.size
    private val meetingStart = deliveryStart + deliveryKeywords.size
    private val urgentStart = meetingStart + meetingKeywords.size
    private val financeStart = urgentStart + urgentKeywords.size
    private val scamStart = financeStart + financeSenders.size

    private val staticTrie = AhoCorasickTrie(
        promoKeywords + deliveryKeywords + meetingKeywords + urgentKeywords + financeSenders + scamTriggerPhrases
    )

    @Volatile private var cachedUserKeysSig: String = ""
    @Volatile private var cachedUserTrie: AhoCorasickTrie? = null
    @Volatile private var userVipRange = 0..0
    @Volatile private var userSpotRange = 0..0
    @Volatile private var userBlackRange = 0..0

    @Volatile private var cachedCustomSkipKey: String = ""
    @Volatile private var cachedCustomSkipRegex: Regex? = null
    @Volatile private var cachedDictJson: String = ""
    @Volatile private var cachedDictRules: List<Pair<Regex, String>> = emptyList()
    @Volatile private var lastTrxIdSeen: String = ""

    private val emojiMeanings = mapOf(
        "❤️" to " heart ", "❤" to " heart ", "🔥" to " fire ", "😂" to " laughing ",
        "👍" to " thumbs up ", "⚠️" to " warning ", "⚠" to " warning ", "✅" to " check ",
        "❌" to " cross ", "🎉" to " celebration ", "😭" to " crying ", "🙏" to " please "
    )

    private val banglishStrongMarkers = setOf(
        "kmn", "kemon", "kothay", "achen", "acho", "acchi", "aschi", "asho", "bashay", "basay",
        "taratari", "bhalo", "valo", "korbo", "korchi", "korso", "korsi", "parbo", "parchi",
        "lagbe", "lagse", "disi", "diyechi", "dibo", "pathai", "pathano", "pathaichi", "pathao",
        "dhonnobad", "somossa", "dorkar", "ajke", "ratre", "shokal", "shokale", "dupur", "bikal",
        "sondha", "shondha", "hoyeche", "hoise", "hoilo", "hobena", "thakbo", "thako", "keno",
        "kobe", "koto", "bolbo", "bolsi", "shuno", "dekho", "dekhi", "dekhlam", "bujhlam",
        "bujhsi", "bujho", "janina", "bhai", "vai", "apni", "apnar", "tumi", "tomar", "tmr",
        "amake", "amar", "amra", "taka", "namaz", "namaj", "rickshaw", "ekhon", "jabo",
        "jacchi", "ashbo", "asbo", "khabo", "brishti", "shobai", "sobai", "kichu", "kisu",
        "onek", "khub", "hocche", "hoche", "asche", "ashche", "gelam", "bondhu", "dosto",
        "kire", "obostha", "chole", "ber", "hoisi", "ghurte", "khawa", "ekdom", "asole",
        "sotti", "shotti", "mitthe", "ektu", "paisi", "payesi", "pabo", "jaitesi", "ghumabo",
        "uthsi", "amma", "abbu", "apu", "bhaiya", "mama", "chacha", "khala", "fupu",
        "ekhoni", "tarpor", "bujhina", "bhule", "vule", "gesi", "inshallah", "alhamdulillah"
    )

    private val banglishWeakMarkers = setOf(
        "ami", "tui", "ki", "na", "nai", "nei", "ha", "ji", "koi", "tk", "e", "er", "ke",
        "te", "ta", "ar", "ebong", "kintu", "jodi", "ache", "ase", "hobe", "koro", "bolo",
        "cholo", "dao", "nao", "pore", "kal", "aj", "shob", "sob", "beshi", "kom", "thik",
        "bon", "bari", "gram", "theke", "jonno", "sathe", "shathe", "age", "mone", "hoy"
    )

    private val englishLoanwords = setOf(
        "office", "meeting", "zoom", "meet", "teams", "link", "check", "call", "phone", "mobile",
        "charge", "charger", "battery", "internet", "wifi", "data", "vpn", "otp", "pin", "pass",
        "password", "code", "bank", "bkash", "nagad", "rocket", "upay", "cellfin", "card",
        "order", "parcel", "delivery", "delivered", "rider", "uber", "pathao", "foodpanda",
        "daraz", "chaldal", "urgent", "emergency", "time", "minute", "minutes", "min", "hour",
        "hours", "hr", "second", "seconds", "sec", "ok", "okay", "sorry", "thanks", "thank",
        "please", "pls", "plz", "hello", "hi", "bye", "good", "morning", "night", "afternoon",
        "evening", "class", "exam", "test", "interview", "project", "file", "app", "update",
        "message", "msg", "email", "mail", "group", "video", "audio", "photo", "pic", "picture",
        "location", "map", "gps", "hospital", "doctor", "ambulance", "bus", "train", "ticket",
        "flight", "hotel", "room", "shop", "market", "price", "discount", "offer", "cashback",
        "payment", "pay", "paid", "bill", "balance", "account", "number", "sir", "madam", "boss",
        "bro", "friend", "facebook", "fb", "whatsapp", "messenger", "telegram", "youtube",
        "google", "chrome", "status", "story", "live", "online", "offline", "busy", "free",
        "ready", "done", "confirm", "confirmed", "cancel", "cancelled", "problem", "issue",
        "fix", "send", "sent", "receive", "received", "wait", "waiting", "start", "stop",
        "open", "close", "save", "share", "copy", "download", "upload", "install", "login",
        "logout", "verify", "verified", "home", "work", "late", "early", "today", "tomorrow",
        "alert", "warning", "security", "server", "network", "recharge", "cash", "credit", "debit"
    )

    private val banglishDict = mapOf(
        "kmn" to "কেমন", "kemon" to "কেমন", "tmr" to "তোমার", "tomar" to "তোমার",
        "ami" to "আমি", "amake" to "আমাকে", "amar" to "আমার", "amra" to "আমরা",
        "tumi" to "তুমি", "apni" to "আপনি", "apnar" to "আপনার", "apnake" to "আপনাকে",
        "bhai" to "ভাই", "vai" to "ভাই", "bhaiya" to "ভাইয়া", "apu" to "আপু", "bon" to "বোন",
        "amma" to "আম্মা", "abbu" to "আব্বু", "mama" to "মামা", "chacha" to "চাচা",
        "khala" to "খালা", "fupu" to "ফুফু", "dadu" to "দাদু", "nanu" to "নানু",
        "kothay" to "কোথায়", "koi" to "কই", "kire" to "কীরে", "obostha" to "অবস্থা",
        "achen" to "আছেন", "acho" to "আছো", "acchi" to "আছি", "asi" to "আছি",
        "asho" to "আসো", "aschi" to "আসছি", "asbo" to "আসবো", "ashbo" to "আসবো",
        "jabo" to "যাবো", "jacchi" to "যাচ্ছি", "jaitesi" to "যাচ্ছি", "gelam" to "গেলাম",
        "khabo" to "খাবো", "khawa" to "খাওয়া", "ghumabo" to "ঘুমাবো", "uthsi" to "উঠেছি",
        "valo" to "ভালো", "bhalo" to "ভালো", "khobor" to "খবর", "taratari" to "তাড়াতাড়ি",
        "bashay" to "বাসায়", "basay" to "বাসায়", "bari" to "বাড়ি", "ghore" to "ঘরে",
        "baire" to "বাইরে", "niche" to "নিচে", "upore" to "উপরে", "pashe" to "পাশে",
        "kache" to "কাছে", "kachhe" to "কাছে", "piche" to "পিছে", "dure" to "দূরে",
        "rasta" to "রাস্তা", "rastay" to "রাস্তায়", "gadi" to "গাড়ি", "gari" to "গাড়ি",
        "rickshaw" to "রিকশা", "gram" to "গ্রাম", "shohor" to "শহর",
        "korbo" to "করব", "korchi" to "করছি", "koro" to "করো", "korso" to "করছো",
        "korsi" to "করেছি", "parbo" to "পারব", "parbona" to "পারব না", "pari" to "পারি",
        "parina" to "পারি না", "lagbe" to "লাগবে", "lagbena" to "লাগবে না", "lagse" to "লাগসে",
        "disi" to "দিয়েছি", "diyechi" to "দিয়েছি", "dibo" to "দিবো", "dao" to "দাও", "nao" to "নাও",
        "pathai" to "পাঠাই", "pathao" to "পাঠাও", "pathaichi" to "পাঠিয়েছি",
        "paisi" to "পেয়েছি", "payesi" to "পেয়েছি", "pabo" to "পাবো",
        "ekhon" to "এখন", "ekhoni" to "এখনই", "pore" to "পরে", "tarpor" to "তারপর",
        "kal" to "কাল", "ajke" to "আজকে", "aj" to "আজ", "ratre" to "রাতে",
        "shokal" to "সকাল", "shokale" to "সকালে", "dupur" to "দুপুর", "bikal" to "বিকাল",
        "sondha" to "সন্ধ্যা", "shondha" to "সন্ধ্যা", "kotha" to "কথা", "bolbo" to "বলব",
        "bolo" to "বলো", "bolsi" to "বলেছি", "bolse" to "বলেছে", "shuno" to "শোনো",
        "dekho" to "দেখো", "dekhi" to "দেখি", "dekhlam" to "দেখলাম", "keno" to "কেন",
        "ki" to "কী", "kobe" to "কবে", "koto" to "কত", "tk" to "টাকা", "taka" to "টাকা",
        "hobe" to "হবে", "hobena" to "হবে না", "hoyeche" to "হয়েছে", "hoise" to "হয়েছে",
        "hoilo" to "হইলো", "hoisi" to "হয়েছি", "hocche" to "হচ্ছে", "hocchena" to "হচ্ছে না",
        "asche" to "আসছে", "ashche" to "আসছে", "jacche" to "যাচ্ছে", "geche" to "গেছে",
        "gesi" to "গেছি", "chole" to "চলে", "ber" to "বের", "ghurte" to "ঘুরতে",
        "na" to "না", "nai" to "নাই", "nei" to "নেই", "ha" to "হ্যাঁ", "hya" to "হ্যাঁ", "ji" to "জি",
        "dhonnobad" to "ধন্যবাদ", "allah" to "আল্লাহ", "inshallah" to "ইনশাআল্লাহ",
        "alhamdulillah" to "আলহামদুলিল্লাহ", "subhanallah" to "সুবহানাল্লাহ",
        "mashallah" to "মাশাআল্লাহ", "jazakallah" to "জাযাকাল্লাহ",
        "assalamu" to "আসসালামু", "alaikum" to "আলাইকুম",
        "assalamualaikum" to "আসসালামু আলাইকুম", "walaikumussalam" to "ওয়ালাইকুমুস সালাম",
        "eid" to "ঈদ", "mubarak" to "মোবারক", "jumma" to "জুম্মা",
        "namaz" to "নামাজ", "namaj" to "নামাজ", "dorkar" to "দরকার", "somossa" to "সমস্যা",
        "thakbo" to "থাকব", "thako" to "থাকো", "ache" to "আছে", "ase" to "আছে",
        "e" to "এ", "er" to "এর", "ke" to "কে", "te" to "তে", "ta" to "টা", "ti" to "টি",
        "gulo" to "গুলো", "o" to "ও", "ar" to "আর", "ebong" to "এবং", "kintu" to "কিন্তু",
        "tobe" to "তবে", "jodi" to "যদি", "tahole" to "তাহলে", "to" to "তো",
        "theke" to "থেকে", "jonno" to "জন্য", "sathe" to "সাথে", "shathe" to "সাথে",
        "moddhe" to "মধ্যে", "porjonto" to "পর্যন্ত", "age" to "আগে",
        "ei" to "এই", "oi" to "ওই", "eta" to "এটা", "ota" to "ওটা",
        "ekta" to "একটা", "duita" to "দুইটা", "ektu" to "একটু", "ekdom" to "একদম",
        "asole" to "আসলে", "sotti" to "সত্যি", "shotti" to "সত্যি", "mitthe" to "মিথ্যা",
        "shob" to "সব", "sob" to "সব", "shobai" to "সবাই", "sobai" to "সবাই",
        "kichu" to "কিছু", "kisu" to "কিছু", "onek" to "অনেক", "khub" to "খুব",
        "bujhlam" to "বুঝলাম", "bujhsi" to "বুঝেছি", "bujho" to "বুঝো", "bujhina" to "বুঝি না",
        "jani" to "জানি", "janina" to "জানি না", "mone" to "মনে", "hoy" to "হয়",
        "bhule" to "ভুলে", "vule" to "ভুলে", "thik" to "ঠিক",
        "dhaka" to "ঢাকা", "mirpur" to "মিরপুর", "uttara" to "উত্তরা",
        "dhanmondi" to "ধানমন্ডি", "gulshan" to "গুলশান", "banani" to "বনানী",
        "chittagong" to "চট্টগ্রাম", "sylhet" to "সিলেট", "rajshahi" to "রাজশাহী", "khulna" to "খুলনা"
    )

    private val avroClusters3 = mapOf(
        "cch" to "চ্ছ", "chh" to "ছ", "sch" to "সছ", "shc" to "শ্চ",
        "sht" to "ষ্ট", "ndh" to "ন্ধ", "kkh" to "ক্ষ", "ksh" to "ক্ষ",
        "ngg" to "ঙ্গ", "shw" to "শ্ব", "stw" to "স্ত্ব"
    )

    private val avroClusters2 = mapOf(
        "kh" to "খ", "gh" to "ঘ", "ng" to "ং", "ch" to "চ", "jh" to "ঝ",
        "th" to "থ", "dh" to "ধ", "ph" to "ফ", "bh" to "ভ", "sh" to "শ",
        "rh" to "ঢ়", "rr" to "ড়", "st" to "স্ত", "sk" to "স্ক", "sp" to "স্প",
        "sw" to "স্ব", "hw" to "হ্ব", "nt" to "ন্ত", "nd" to "ন্দ", "mp" to "ম্প",
        "mb" to "ম্ব", "nk" to "ঙ্ক", "nj" to "ঞ্জ", "nc" to "ঞ্চ",
        "kt" to "ক্ত", "pt" to "প্ত", "pr" to "প্র", "br" to "ব্র", "kr" to "ক্র",
        "gr" to "গ্র", "tr" to "ত্র", "dr" to "দ্র", "kk" to "ক্ক", "tt" to "ত্ত",
        "dd" to "দ্দ", "nn" to "ন্ন", "mm" to "ম্ম", "ll" to "ল্ল", "pp" to "প্প",
        "bb" to "ব্ব", "ss" to "স্স", "jj" to "জ্জ"
    )

    private val avroConsonants1 = mapOf(
        'k' to "ক", 'g' to "গ", 'c' to "চ", 'j' to "জ", 't' to "ত",
        'd' to "দ", 'n' to "ন", 'p' to "প", 'f' to "ফ", 'b' to "ব",
        'v' to "ভ", 'm' to "ম", 'r' to "র", 'l' to "ল", 's' to "স",
        'h' to "হ", 'w' to "ও", 'z' to "জ", 'q' to "ক", 'x' to "ক্স"
    )

    private fun isVowelChar(ch: Char): Boolean = ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u'

    fun process(
        prefs: LexoraPrefs,
        packageName: String,
        appName: String,
        rawTitle: String,
        rawBody: String,
        conversationTitle: String?,
        isScreenLocked: Boolean,
        isRepeatSenderRecent: Boolean = false
    ): ProcessedSpeech? {
        val cleanTitleIn = BanglaPronunciationNormalizer.normalizeUnicode(rawTitle)
        val cleanBodyIn = BanglaPronunciationNormalizer.normalizeUnicode(rawBody)
        val combined = "$cleanTitleIn $cleanBodyIn".trim()
        if (combined.isEmpty()) return null
        val combinedLower = combined.lowercase(Locale.ENGLISH)

        val (isVip, isSpotlight, isBlacklisted) = matchUserLists(prefs, combinedLower)
        if (isBlacklisted) return null

        val hasOtp = otpRegex.containsMatchIn(combined)
        val extractedOtp = if (hasOtp) otpCodeExtractRegex.find(combined)?.groupValues?.get(1) ?: "" else ""
        if (extractedOtp.isNotEmpty() && prefs.otpVaultEnabled) {
            prefs.saveOtpEntry(extractedOtp, cleanTitleIn.ifBlank { appName })
        }

        val extractedPhone = phoneExtractRegex.find(combined)?.value ?: ""
        val extractedMeetingUrl = meetingUrlRegex.find(combined)?.value ?: ""
        val extractedUrl = extractedMeetingUrl.ifEmpty { urlRegex.find(combined)?.value ?: "" }
        if (extractedMeetingUrl.isNotEmpty()) {
            prefs.saveMeetingLink(appName, extractedMeetingUrl)
        }

        val staticMatches = staticTrie.findAllPatternIds(combinedLower)
        val isScamRisk = evaluateScamRisk(
            combinedLower = combinedLower,
            staticMatches = staticMatches,
            extractedUrl = extractedUrl,
            isMeetingUrl = extractedMeetingUrl.isNotEmpty()
        )
        if (isScamRisk) {
            prefs.appendSecurityEvent("SCAM_SHIELD", "Flagged suspicious message from ${cleanTitleIn.ifBlank { appName }}")
        }

        if (prefs.hideOtpMessages && hasOtp) return null

        val customSkip = getCompiledSkipRegex(prefs.customRegexSkip)
        if (customSkip != null && customSkip.containsMatchIn(combined)) return null

        val isFinance = staticMatches.any { it in financeStart until scamStart }
        val (priorityScore, categoryTag) = evaluatePriority(
            staticMatches = staticMatches,
            isVip = isVip,
            isSpotlight = isSpotlight,
            isScamRisk = isScamRisk,
            isFinance = isFinance,
            hasOtp = hasOtp,
            hasMeetingUrl = extractedMeetingUrl.isNotEmpty()
        )

        if (!isVip && !isSpotlight && !isScamRisk) {
            if (prefs.getMutedCategories().contains(categoryTag)) return null
            if (prefs.smartPromoFilterEnabled && categoryTag == "PROMO") return null
            if (priorityScore < prefs.priorityThreshold) return null
        }

        val effectiveMode = when {
            prefs.privacyOnLockScreen && isScreenLocked -> ReadMode.TITLE_ONLY
            prefs.activeProfile == SmartProfile.RIDING -> ReadMode.TITLE_ONLY
            prefs.activeProfile == SmartProfile.STUDY -> ReadMode.SMART_SUMMARY
            else -> prefs.readMode
        }

        var body = cleanBodyIn
        if (isFinance && !isScamRisk) {
            val finResult = parseFinancialSummary(cleanTitleIn, body)
            if (finResult != null) {
                val isDuplicateTrx = finResult.trxId.isNotEmpty() && finResult.trxId == lastTrxIdSeen
                if (!isDuplicateTrx) {
                    if (finResult.trxId.isNotEmpty()) lastTrxIdSeen = finResult.trxId
                    prefs.recordFinanceTx(
                        provider = finResult.provider,
                        type = finResult.txType,
                        amount = finResult.amountValue,
                        rawTitle = cleanTitleIn.ifBlank { appName }
                    )
                }
                if (prefs.smartFinancialParser) {
                    body = finResult.spokenSummary
                }
            }
        }

        if (isScamRisk && extractedUrl.isNotEmpty()) {
            body = body.replace(urlRegex, " a flagged suspicious link ")
        } else if (prefs.cleanUrls) {
            body = body.replace(urlRegex, " a web link ")
        }
        body = body.replace(markdownRegex, " ")

        if (prefs.emojiMeaningMode) {
            emojiMeanings.forEach { (sym, word) ->
                if (body.contains(sym)) body = body.replace(sym, word)
            }
        }
        if (prefs.cleanEmojis) body = body.replace(emojiRegex, "")

        if (prefs.expandAbbreviations) {
            body = expandCommonAbbreviations(body, prefs.banglishBridgeEnabled)
        }

        var middleName = cleanTitleIn.ifBlank { appName }
        if (prefs.groupChatSeparate && !conversationTitle.isNullOrBlank() &&
            !conversationTitle.equals(cleanTitleIn, ignoreCase = true)
        ) {
            middleName = "$cleanTitleIn in $conversationTitle"
        }

        getCompiledDictionary(prefs).forEach { (pattern, replacement) ->
            middleName = middleName.replace(pattern, " $replacement ")
            body = body.replace(pattern, " $replacement ")
        }

        if (extractedOtp.isNotEmpty() && !prefs.hideOtpMessages) {
            val spacedOtp = extractedOtp.toCharArray().joinToString(" ")
            body = body.replace(extractedOtp, spacedOtp)
        } else if (prefs.digitByDigitNumbers) {
            body = body.replace(digitSeqRegex) { it.value.toCharArray().joinToString(" ") }
        }

        middleName = middleName.trim().replace(multiSpaceRegex, " ")
        body = BanglaPronunciationNormalizer.truncateSafeAtWordBoundary(
            body.trim().replace(multiSpaceRegex, " "),
            prefs.maxSpeechChars
        )

        val header = if (prefs.conversationMemoryEnabled && isRepeatSenderRecent) {
            "$middleName again"
        } else {
            val part1 = prefs.getPart1ForApp(packageName).trim()
            val part2 = prefs.getPart2ForApp(packageName).trim()
            listOf(part1, middleName, part2).filter { it.isNotEmpty() }.joinToString(", ")
        }

        var finalSpeech = when (effectiveMode) {
            ReadMode.TITLE_ONLY -> header
            ReadMode.SMART_SUMMARY -> {
                val summary = summarizeExtractive(body, maxChars = 140)
                if (summary.isNotBlank() && !summary.equals(middleName, ignoreCase = true)) {
                    "$header. $summary"
                } else {
                    header
                }
            }
            ReadMode.FULL_MESSAGE -> {
                if (body.isNotBlank() && !body.equals(middleName, ignoreCase = true)) {
                    "$header. $body"
                } else {
                    header
                }
            }
        }

        if (prefs.dynamicGreetingEnabled && !isRepeatSenderRecent && !isScamRisk) {
            val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val greet = when (hr) {
                in 5..11 -> "Morning update"
                in 12..16 -> "Afternoon update"
                in 17..20 -> "Evening update"
                else -> "Night update"
            }
            finalSpeech = "$greet. $finalSpeech"
        }

        if (prefs.includeTimestamp) {
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            finalSpeech = "$timeStr. $finalSpeech"
        }

        val signOff = prefs.dynamicSignOffText.trim()
        if (signOff.isNotEmpty() && !isScamRisk) {
            finalSpeech = "$finalSpeech. $signOff"
        }

        finalSpeech = BanglaPronunciationNormalizer.normalizeUnicode(finalSpeech)
        val totalLetters = letterRegex.findAll(finalSpeech).count().coerceAtLeast(1)
        val banglaCount = banglaCharRegex.findAll(finalSpeech).count()
        val isBnDom = (banglaCount.toFloat() / totalLetters) >= 0.20f

        if (isScamRisk) {
            val scamPrefix = if (isBnDom) {
                "সতর্কতা! এটি একটি সন্দেহজনক ফিশিং বা প্রতারণামূলক মেসেজ হতে পারে।"
            } else {
                "Warning! Possible scam or phishing alert."
            }
            finalSpeech = "$scamPrefix $finalSpeech"
        }

        finalSpeech = BanglaPronunciationNormalizer.prepareForTts(finalSpeech, isBanglaContext = isBnDom)

        return ProcessedSpeech(
            text = finalSpeech,
            isUrgentVip = isVip || isSpotlight || isScamRisk,
            isBanglaDominant = isBnDom,
            priorityScore = priorityScore,
            categoryTag = categoryTag,
            isSpotlight = isSpotlight,
            extractedOtp = extractedOtp,
            extractedPhone = extractedPhone,
            extractedUrl = extractedUrl,
            isMeetingLink = extractedMeetingUrl.isNotEmpty(),
            segments = splitByScript(finalSpeech),
            isScamRisk = isScamRisk
        )
    }

    fun evaluateScamRisk(
        combinedLower: String,
        staticMatches: Set<Int> = staticTrie.findAllPatternIds(combinedLower),
        extractedUrl: String,
        isMeetingUrl: Boolean = false
    ): Boolean {
        if (safeOtpDisclaimerPhrases.any { combinedLower.contains(it) }) {
            return false
        }
        if (staticMatches.any { it >= scamStart }) {
            return true
        }
        if (extractedUrl.isBlank() || isMeetingUrl) return false

        if (ipUrlRegex.containsMatchIn(extractedUrl) || punycodeRegex.containsMatchIn(extractedUrl)) {
            return true
        }
        val host = hostExtractRegex.find(extractedUrl)?.groupValues?.get(1)?.lowercase(Locale.ENGLISH) ?: ""
        if (host.isEmpty()) return false

        val isOfficial = trustedOfficialDomains.any { dom -> host == dom || host.endsWith(".$dom") }
        if (isOfficial) return false

        val hasFinanceOrBrandContext = staticMatches.any { it in financeStart until scamStart } ||
            spoofedBrandWords.any { combinedLower.contains(it) }

        if (shortenerRegex.containsMatchIn(extractedUrl) && hasFinanceOrBrandContext) {
            return true
        }
        if (highRiskTlds.any { host.endsWith(it) } && (hasFinanceOrBrandContext || combinedLower.contains("login") || combinedLower.contains("verify"))) {
            return true
        }
        if (spoofedBrandWords.any { brand -> host.contains(brand) } && !isOfficial) {
            return true
        }
        return false
    }

    fun splitByScript(input: String): List<SpeechSegment> {
        if (input.isBlank()) return emptyList()
        val normalized = BanglaPronunciationNormalizer.normalizeUnicode(input)
        val segments = mutableListOf<SpeechSegment>()
        val buf = StringBuilder()
        var currentIsBn: Boolean? = null

        for (ch in normalized) {
            val charScriptBn: Boolean? = when {
                ch in '\u0980'..'\u09FF' -> true
                ch in 'A'..'Z' || ch in 'a'..'z' -> false
                else -> null
            }
            if (charScriptBn != null) {
                if (currentIsBn != null && currentIsBn != charScriptBn && buf.isNotEmpty()) {
                    val part = buf.toString().trim()
                    if (part.isNotEmpty()) segments.add(SpeechSegment(part, currentIsBn))
                    buf.clear()
                }
                currentIsBn = charScriptBn
            }
            buf.append(ch)
        }
        val tail = buf.toString().trim()
        if (tail.isNotEmpty()) {
            segments.add(SpeechSegment(tail, currentIsBn ?: false))
        }
        return segments
    }

    private fun summarizeExtractive(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val sentences = text.split(Regex("(?<=[.!?।\\n])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (sentences.size <= 1) return BanglaPronunciationNormalizer.truncateSafeAtWordBoundary(text, maxChars)

        val freq = HashMap<String, Int>()
        val wordRegex = Regex("[\\p{L}\\p{N}]{2,}")
        sentences.forEach { s ->
            wordRegex.findAll(s.lowercase(Locale.ENGLISH)).forEach { m ->
                freq[m.value] = (freq[m.value] ?: 0) + 1
            }
        }

        val scored = sentences.mapIndexed { idx, s ->
            var score = 0.0
            val words = wordRegex.findAll(s.lowercase(Locale.ENGLISH)).toList()
            words.forEach { w -> score += (freq[w.value] ?: 1).toDouble() }
            if (words.isNotEmpty()) score /= words.size.toDouble()
            if (idx == 0) score += 0.6
            if (s.any { it.isDigit() }) score += 0.8
            Triple(idx, score, s)
        }.sortedByDescending { it.second }

        val best = scored.first().third
        return BanglaPronunciationNormalizer.truncateSafeAtWordBoundary(best, maxChars)
    }

    private fun matchUserLists(prefs: LexoraPrefs, combinedLower: String): Triple<Boolean, Boolean, Boolean> {
        val sig = "${prefs.vipKeywordsRaw}|${prefs.spotlightKeywordsRaw}|${prefs.blacklistWordsRaw}"
        if (sig != cachedUserKeysSig || cachedUserTrie == null) {
            val vips = prefs.getVipKeywords()
            val spots = prefs.getSpotlightKeywords()
            val blacks = prefs.getBlacklistWords()
            userVipRange = 0 until vips.size
            userSpotRange = vips.size until (vips.size + spots.size)
            userBlackRange = (vips.size + spots.size) until (vips.size + spots.size + blacks.size)
            cachedUserTrie = AhoCorasickTrie(vips + spots + blacks)
            cachedUserKeysSig = sig
        }
        val hits = cachedUserTrie?.findAllPatternIds(combinedLower) ?: emptySet()
        return Triple(
            hits.any { it in userVipRange },
            hits.any { it in userSpotRange },
            hits.any { it in userBlackRange }
        )
    }

    private fun getCompiledSkipRegex(raw: String): Regex? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed != cachedCustomSkipKey) {
            cachedCustomSkipKey = trimmed
            cachedCustomSkipRegex = runCatching { Regex(trimmed, RegexOption.IGNORE_CASE) }.getOrNull()
        }
        return cachedCustomSkipRegex
    }

    private fun getCompiledDictionary(prefs: LexoraPrefs): List<Pair<Regex, String>> {
        val rawJson = prefs.sp.getString("pronunciation_dict", """{"৳":"Taka","Tk":"Taka"}""") ?: "{}"
        if (rawJson != cachedDictJson) {
            cachedDictJson = rawJson
            val rules = mutableListOf<Pair<Regex, String>>()
            prefs.getPronunciationMap().forEach { (key, replacement) ->
                val trimmedKey = key.trim()
                if (trimmedKey.isNotEmpty()) {
                    val pattern = if (trimmedKey.all { it.isLetterOrDigit() && it.code < 128 }) {
                        Regex("(?<![A-Za-z0-9_])${Regex.escape(trimmedKey)}(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
                    } else if (trimmedKey.any { !it.isLetterOrDigit() }) {
                        Regex("(?<!\\p{L})${Regex.escape(trimmedKey)}", RegexOption.IGNORE_CASE)
                    } else {
                        Regex("(?<![\\p{L}\\p{N}])${Regex.escape(trimmedKey)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                    }
                    rules.add(pattern to replacement)
                }
            }
            cachedDictRules = rules
        }
        return cachedDictRules
    }

    private fun evaluatePriority(
        staticMatches: Set<Int>,
        isVip: Boolean,
        isSpotlight: Boolean,
        isScamRisk: Boolean,
        isFinance: Boolean,
        hasOtp: Boolean,
        hasMeetingUrl: Boolean
    ): Pair<Int, String> {
        if (isVip) return 100 to "VIP"
        if (isScamRisk) return 98 to "SCAM_RISK"
        if (isSpotlight) return 96 to "SPOTLIGHT"
        if (isFinance) return 90 to "FINANCE"
        if (hasOtp) return 88 to "OTP_AUTH"
        if (hasMeetingUrl || staticMatches.any { it in meetingStart until urgentStart }) return 84 to "MEETING"
        if (staticMatches.any { it in deliveryStart until meetingStart }) return 82 to "DELIVERY_RIDE"
        if (staticMatches.any { it in urgentStart until financeStart }) return 80 to "URGENT"
        if (staticMatches.any { it in promoStart until deliveryStart }) return 15 to "PROMO"
        return 60 to "MESSAGE"
    }

    private data class FinanceParseResult(
        val provider: String,
        val txType: String,
        val amountValue: Double,
        val trxId: String,
        val spokenSummary: String
    )

    private fun parseFinancialSummary(title: String, body: String): FinanceParseResult? {
        val rawAmountStr = amountRegex.find(body)?.groupValues?.get(1)
            ?: banglaAmountRegex.find(body)?.groupValues?.get(1)
            ?: return null
        val normalizedNum = banglaToEnglishDigits(rawAmountStr).replace(",", "").toDoubleOrNull() ?: return null
        val rawBalStr = balanceRegex.find(body)?.groupValues?.get(1)
        val trxId = trxIdRegex.find(body)?.groupValues?.get(1) ?: ""
        val lower = body.lowercase(Locale.ENGLISH)
        val titleLower = title.lowercase(Locale.ENGLISH)
        val provider = when {
            titleLower.contains("bkash") || lower.contains("bkash") || lower.contains("বিকাশ") -> "bKash"
            titleLower.contains("nagad") || lower.contains("nagad") || lower.contains("নগদ") -> "Nagad"
            titleLower.contains("rocket") || lower.contains("rocket") || lower.contains("রকেট") -> "Rocket"
            titleLower.contains("upay") || lower.contains("upay") || lower.contains("উপায়") -> "Upay"
            titleLower.contains("cellfin") || lower.contains("cellfin") || lower.contains("সেলফিন") -> "CellFin"
            lower.contains("desco") -> "DESCO"
            lower.contains("dpdc") -> "DPDC"
            lower.contains("wasa") -> "WASA"
            lower.contains("titas") -> "Titas"
            lower.contains("ebl") || lower.contains("eastern bank") -> "EBL"
            lower.contains("city bank") || lower.contains("citytouch") -> "City Bank"
            lower.contains("brac") -> "BRAC Bank"
            lower.contains("islami bank") -> "Islami Bank"
            lower.contains("bank") -> title.ifBlank { "Bank" }
            else -> title.ifBlank { "Account" }
        }
        val balTail = if (!rawBalStr.isNullOrBlank()) ". Balance $rawBalStr Taka" else ""
        return when {
            lower.contains("received") || lower.contains("cash in") || lower.contains("credited") ||
                lower.contains("remittance") || lower.contains("refund") || lower.contains("পেয়েছেন") ->
                FinanceParseResult(provider, "IN", normalizedNum, trxId, "$provider received $rawAmountStr Taka$balTail")
            lower.contains("bill") || lower.contains("payment") || lower.contains("paid") ||
                lower.contains("বিল") || lower.contains("পেমেন্ট") ->
                FinanceParseResult(provider, "PAYMENT", normalizedNum, trxId, "$provider payment $rawAmountStr Taka$balTail")
            lower.contains("recharge") || lower.contains("রিচার্জ") ->
                FinanceParseResult(provider, "RECHARGE", normalizedNum, trxId, "$provider mobile recharge $rawAmountStr Taka$balTail")
            lower.contains("send money") || lower.contains("cash out") || lower.contains("debited") ||
                lower.contains("withdrawn") || lower.contains("atm") || lower.contains("পাঠানো") ->
                FinanceParseResult(provider, "OUT", normalizedNum, trxId, "$provider sent $rawAmountStr Taka$balTail")
            else -> null
        }
    }

    private fun banglaToEnglishDigits(input: String): String =
        BanglaPronunciationNormalizer.banglaToAsciiDigits(input)

    fun convertBanglishSentenceForTest(input: String): String = expandCommonAbbreviations(input, true)

    private fun expandCommonAbbreviations(input: String, banglishBridge: Boolean): String {
        var out = input
            .replace(Regex("\\bMSG\\b", RegexOption.IGNORE_CASE), "Message")
            .replace(Regex("\\bASAP\\b", RegexOption.IGNORE_CASE), "As soon as possible")
            .replace(Regex("\\bOTW\\b", RegexOption.IGNORE_CASE), "On the way")
            .replace(Regex("\\bPLS\\b", RegexOption.IGNORE_CASE), "Please")
            .replace(Regex("\\bPLZ\\b", RegexOption.IGNORE_CASE), "Please")
            .replace(Regex("\\bTHX\\b", RegexOption.IGNORE_CASE), "Thanks")
            .replace(Regex("\\bFYI\\b", RegexOption.IGNORE_CASE), "For your information")
            .replace(Regex("\\bETA\\b", RegexOption.IGNORE_CASE), "Estimated arrival")
            .replace(Regex("\\bCOD\\b", RegexOption.IGNORE_CASE), "Cash on delivery")
            .replace(Regex("\\bBRB\\b", RegexOption.IGNORE_CASE), "Be right back")
            .replace(Regex("\\bIDK\\b", RegexOption.IGNORE_CASE), "I do not know")

        if (banglishBridge) {
            val tokens = out.split(" ")
            val hasBanglaAlready = banglaCharRegex.containsMatchIn(out)
            var strongHits = 0
            var weakHits = 0
            for (tok in tokens) {
                val core = tok.trim { !it.isLetterOrDigit() }.lowercase(Locale.ENGLISH)
                if (core.isEmpty()) continue
                if (core in banglishStrongMarkers) strongHits++
                else if (core in banglishWeakMarkers) weakHits++
            }
            val isBanglishContext = strongHits >= 1 || (hasBanglaAlready && weakHits >= 1) || weakHits >= 3
            if (isBanglishContext) {
                out = tokens.joinToString(" ") { convertBanglishToken(it) }
            }
        }
        return out
    }

    private fun convertBanglishToken(rawToken: String): String {
        if (rawToken.isEmpty()) return rawToken
        var start = 0
        var end = rawToken.length
        while (start < end && !rawToken[start].isLetterOrDigit()) start++
        while (end > start && !rawToken[end - 1].isLetterOrDigit()) end--
        if (start >= end) return rawToken

        val prefix = rawToken.substring(0, start)
        val core = rawToken.substring(start, end)
        val suffix = rawToken.substring(end)

        if (core.any { !it.isLetter() || it.code >= 128 }) return rawToken
        if (core.length >= 2 && core.all { it.isUpperCase() }) return rawToken

        val lower = core.lowercase(Locale.ENGLISH)
        banglishDict[lower]?.let { return "$prefix$it$suffix" }
        if (lower in englishLoanwords) return rawToken

        val converted = transliterateAvroBanglish(lower)
        return "$prefix$converted$suffix"
    }

    private fun transliterateAvroBanglish(w: String): String {
        val len = w.length
        val out = StringBuilder(len * 2)
        var i = 0
        var prevWasConsonant = false

        while (i < len) {
            if (i + 1 < len) {
                val two = w.substring(i, i + 2)
                val vPair: Pair<String, String>? = when (two) {
                    "oi" -> "ঐ" to "ৈ"
                    "ou" -> "ঔ" to "ৌ"
                    "ee", "ii" -> "ঈ" to "ী"
                    "oo" -> "উ" to "ু"
                    else -> null
                }
                if (vPair != null) {
                    out.append(if (prevWasConsonant) vPair.second else vPair.first)
                    prevWasConsonant = false
                    i += 2
                    continue
                }
            }

            val ch = w[i]

            if (isVowelChar(ch)) {
                when (ch) {
                    'a' -> out.append(if (prevWasConsonant) "া" else "আ")
                    'i' -> out.append(if (prevWasConsonant) "ি" else "ই")
                    'u' -> out.append(if (prevWasConsonant) "ু" else "উ")
                    'e' -> out.append(if (prevWasConsonant) "ে" else "এ")
                    'o' -> {
                        if (prevWasConsonant) {
                            if (i == len - 1) out.append("ো")
                        } else {
                            val afterVowel = i > 0 && isVowelChar(w[i - 1])
                            out.append(if (afterVowel) "ও" else "অ")
                        }
                    }
                }
                prevWasConsonant = false
                i += 1
                continue
            }

            if (ch == 'y') {
                if (prevWasConsonant) {
                    out.append("্য")
                } else if (i == 0) {
                    out.append("ইয়")
                } else {
                    out.append("য়")
                }
                prevWasConsonant = false
                i += 1
                continue
            }

            if (i + 3 < len && w.substring(i, i + 4) == "shch") {
                out.append("শ্ছ")
                prevWasConsonant = true
                i += 4
                continue
            }
            if (i + 2 < len) {
                val three = w.substring(i, i + 3)
                val c3 = avroClusters3[three]
                if (c3 != null) {
                    out.append(c3)
                    prevWasConsonant = true
                    i += 3
                    continue
                }
            }

            if (i + 1 < len) {
                val two = w.substring(i, i + 2)
                val c2 = avroClusters2[two]
                if (c2 != null) {
                    out.append(c2)
                    prevWasConsonant = (two != "ng")
                    i += 2
                    continue
                }
            }

            val c1 = avroConsonants1[ch]
            if (c1 != null) {
                out.append(c1)
                prevWasConsonant = true
            } else {
                out.append(ch)
                prevWasConsonant = false
            }
            i += 1
        }
        return out.toString()
    }
}
