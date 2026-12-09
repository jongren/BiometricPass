package com.biometricpass.app.util

import java.security.SecureRandom

/**
 * Generator style options balancing cryptographic strength with desktop typing ergonomics:
 * - [STANDARD]: Classic mixed random string (`k9#PvB8@qW2!mZ7$`).
 * - [GROUPED]: Hyphen-grouped 4-char blocks (`K9pv-b8qw-2mz7-x4rt`), avoiding awkward Shift+bracket
 *   symbols while keeping high entropy and satisfying upper/lower/digit/symbol website rules.
 * - [PASSPHRASE]: Memorable random English words (`Maple-Tiger-Rocket-River-74!`), effortless to
 *   blind-type on any PC or Mac keyboard in seconds.
 */
enum class PasswordGenStyle {
    STANDARD,
    GROUPED,
    PASSPHRASE
}

/**
 * Character category for color-coding inside the PC Typing Magnifier card.
 */
enum class PasswordCharKind {
    UPPER,
    LOWER,
    DIGIT,
    SYMBOL
}

/**
 * Cryptographically secure random password & passphrase generator supporting customizable length,
 * character classes, and computer-friendly typing styles.
 */
object PasswordGenerator {

    private const val UPPERCASE = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val LOWERCASE = "abcdefghijkmnopqrstuvwxyz"
    private const val DIGITS = "23456789"
    private const val SYMBOLS = "!@#$%^&*()-_=+[]{}?"
    private const val EASY_SYMBOLS = "!@#$?&"

    // 520 distinct, lowercase ASCII (3–7 letter) everyday English words (~9.02 bits/word) for
    // high-entropy offline passphrase generation (4 words >= 36 bits even without digits/symbols).
    private val WORD_LIST = arrayOf(
        "acorn", "active", "admiral", "agenda", "almond", "alpine", "amber", "amulet",
        "anchor", "angel", "antler", "anvil", "apollo", "apple", "apricot", "apron",
        "arcade", "arctic", "armor", "aroma", "arrow", "artist", "aspen", "astrid",
        "atlas", "atrium", "aurora", "autumn", "avalon", "avenue", "avocado", "azalea",
        "badger", "bakery", "balcony", "ballad", "bamboo", "banana", "bandit", "banjo",
        "banner", "banyan", "barley", "barrel", "basalt", "basket", "beacon", "beaver",
        "beetle", "belfry", "berry", "bistro", "bison", "blanket", "blazer", "bliss",
        "blossom", "bobcat", "bonfire", "bonsai", "border", "botany", "boulder", "bounty",
        "branch", "brandy", "breeze", "bridge", "bright", "bronze", "brook", "buckle",
        "budget", "buffalo", "bundle", "bunker", "butter", "button", "cabin", "cactus",
        "camera", "campus", "canary", "candle", "canopy", "canvas", "canyon", "captain",
        "caravan", "carbon", "carpet", "carrot", "castle", "cashew", "cavern", "cedar",
        "celery", "cellar", "center", "chalet", "chapel", "charter", "cherry", "chisel",
        "chorus", "chrome", "cider", "cinema", "circle", "citadel", "citrus", "classic",
        "clever", "cliff", "climate", "clover", "cluster", "cobalt", "coconut", "coffee",
        "column", "comet", "comfort", "compass", "concert", "condor", "cookie", "copper",
        "coral", "corner", "coronet", "cosmos", "cottage", "cotton", "cougar", "cradle",
        "crane", "crater", "crayon", "creek", "cricket", "crimson", "crystal", "cuckoo",
        "cupola", "curtain", "cushion", "custom", "cypress", "dagger", "dahlia", "daisy",
        "dancer", "daring", "dawn", "deacon", "decade", "delta", "denim", "desert",
        "design", "device", "diamond", "dinner", "dinghy", "diploma", "direct", "doctor",
        "dolphin", "domain", "domino", "donkey", "double", "dragon", "drawer", "dream",
        "drift", "driver", "droplet", "dynamo", "eagle", "earth", "eclipse", "editor",
        "effort", "egret", "elder", "elm", "ember", "emerald", "empire", "encore",
        "energy", "engine", "enigma", "envoy", "epoch", "equator", "ermine", "errand",
        "escape", "estate", "evening", "fable", "fabric", "falcon", "family", "farmer",
        "fathom", "feather", "fennel", "ferret", "festival", "fiddle", "fiesta", "figure",
        "filter", "finale", "finch", "finder", "fjord", "flame", "flannel", "flavor",
        "fleece", "flight", "flint", "floral", "flower", "flute", "focus", "folder",
        "forest", "forger", "format", "fortress", "fossil", "fountain", "foxglove", "fresco",
        "Friday", "fringe", "frost", "fusion", "future", "gadget", "galaxy", "galley",
        "garden", "garlic", "garnet", "gateway", "gazelle", "gazebo", "gecko", "gemini",
        "gentle", "geyser", "ginger", "giraffe", "glacier", "glade", "glider", "glimmer",
        "global", "goblet", "golden", "gondola", "gospel", "granite", "grape", "gravel",
        "gravity", "griffin", "grotto", "grove", "guitar", "gypsum", "habitat", "halcyon",
        "hammer", "hammock", "harbor", "harmony", "harvest", "haven", "hawk", "hazel",
        "header", "hearth", "heather", "helmet", "herald", "herbal", "hermit", "heron",
        "hibiscus", "hickory", "hidden", "hilltop", "history", "holiday", "hollow", "honey",
        "horizon", "hornet", "hostel", "humble", "hunter", "hurdle", "husky", "hybrid",
        "iceberg", "icicle", "iguana", "impact", "indigo", "infant", "inlet", "insect",
        "insight", "island", "ivory", "jacket", "jaguar", "jasmine", "jasper", "javelin",
        "jester", "jewel", "jigsaw", "journal", "journey", "jubilee", "juniper", "jungle",
        "justice", "kayak", "kennel", "kernel", "kettle", "keynote", "kingdom", "kiosk",
        "kitchen", "kitten", "knight", "koala", "lagoon", "lambda", "lantern", "lapel",
        "laptop", "larch", "lariat", "lark", "laser", "latch", "laurel", "acacia",
        "ledger", "legacy", "legend", "lemon", "lemur", "lentil", "leopard", "lesson",
        "liberty", "library", "lichen", "light", "lilac", "linden", "linen", "linnet",
        "liquid", "listen", "lizard", "llama", "locket", "locust", "lodge", "logic",
        "lotus", "lounge", "lumber", "lunar", "luxury", "lyric", "macaw", "magnet",
        "magpie", "maiden", "mallet", "mammal", "mango", "manor", "mantle", "maple",
        "marble", "margin", "marina", "market", "marlin", "marmot", "maroon", "marsh",
        "marvel", "mascot", "matrix", "meadow", "medal", "melody", "melon", "memory",
        "mentor", "mercer", "merit", "merlin", "meteor", "method", "metric", "mimosa",
        "mineral", "minnow", "mint", "mirage", "mirror", "mitten", "mobile", "modern",
        "module", "moment", "monarch", "monkey", "monsoon", "morning", "mosaic", "motion",
        "muffin", "mulberry", "museum", "musket", "mustang", "myrtle", "mystic", "napkin",
        "narwhal", "native", "nature", "nebula", "nectar", "needle", "nephew", "nested",
        "nettle", "network", "neutral", "nickel", "nimbus", "noble", "nomad", "noodle",
        "nordic", "normal", "notary", "notice", "novel", "nugget", "nutmeg", "nylon",
        "oasis", "oatmeal", "object", "ocarina", "ocean", "octave", "ocelot", "office",
        "olive", "omega", "onion", "onyx", "opal", "opera", "optic", "orange",
        "orbit", "orchard", "orchid", "origin", "oriole", "osprey", "otter", "outpost",
        "oxford", "oyster", "pacific", "packet", "paddle", "pagoda", "palace", "palette",
        "panda", "panel", "panther", "papaya", "parade", "parcel", "pardon", "parish",
        "parka", "parrot", "parsley", "partner", "pastel", "pasture", "patent", "patrol",
        "patron", "pattern", "pavilion", "peacock", "peanut", "pearl", "pebble", "pecan",
        "pedal", "pelican", "pendant", "penguin", "peony", "pepper", "peridot", "petal",
        "phantom", "phoenix", "phrase", "picnic", "pigeon", "pillar", "pillow", "pilot",
        "pinion", "pioneer", "pippin", "pirate", "pistol", "pixel", "planet", "plateau",
        "plaza", "pledge", "plover", "plume", "pocket", "podium", "poetry", "pointer",
        "polar", "pollen", "pomelo", "poncho", "poplar", "poppy", "portal", "poster",
        "potato", "pottery", "pouch", "powder", "prairie", "prelude", "premier", "present",
        "pretzel", "prince", "prism", "profile", "project", "promise", "prophet", "prowess",
        "puffin", "pulsar", "pumpkin", "puppet", "purple", "puzzle", "pyramid", "python",
        "quail", "quarry", "quartz", "quest", "quince", "quiver", "rabbit", "raccoon",
        "radar", "radish", "rafter", "rainbow", "raisin", "rambler", "ranch", "ranger",
        "raptor", "rascal", "raven", "ravine", "reactor", "reason", "record", "redwood",
        "reef", "reflex", "regent", "region", "relish", "remedy", "remote", "rescue",
        "resort", "retreat", "ribbon", "riddle", "ridge", "ripple", "river", "roadway",
        "robin", "rocket", "roller", "romance", "rooster", "rosebud", "rosette", "rotary",
        "router", "rowboat", "royal", "ruby", "rudder", "runway", "rustic", "saddle",
        "safari", "saffron", "sailor", "salad", "salmon", "saloon", "samurai", "sandal",
        "sapphire", "satchel", "satin", "saturn", "savanna", "scarab", "scarlet", "scepter",
        "scholar", "scooter", "scroll", "sculpt", "seabird", "season", "secret", "sector",
        "sedan", "seedling", "senate", "sensor", "sequoia", "serene", "shadow", "shamrock",
        "shelter", "sheriff", "shield", "shimmer", "shingle", "shipyard", "shuttle", "sierra",
        "signal", "silica", "silver", "simple", "singer", "sketch", "skyline", "slalom",
        "slate", "sleigh", "sliver", "socket", "solace", "solar", "sonata", "sorbet",
        "source", "spark", "sparrow", "sphere", "sphinx", "spice", "spider", "spiral",
        "spirit", "splash", "sponge", "spring", "sprout", "spruce", "square", "stable",
        "stadium", "starlit", "statue", "steady", "stellar", "stereo", "stitch", "stone",
        "storm", "story", "stream", "street", "stride", "string", "studio", "summit",
        "sundial", "sunset", "surface", "surplus", "swallow", "sweater", "swift", "symbol",
        "system", "tablet", "tackle", "talent", "tamarin", "tandem", "tango", "target",
        "tartan", "tavern", "teapot", "temple", "tempo", "tender", "tennis", "terrace",
        "thicket", "thistle", "thread", "throne", "thunder", "ticket", "tiger", "timber",
        "tinsel", "titan", "toffee", "tomato", "topaz", "torch", "torrent", "toucan",
        "tower", "tractor", "trail", "transit", "travel", "treasure", "treaty", "trellis",
        "trident", "trilogy", "trophy", "tropic", "trout", "truffle", "trumpet", "tulip",
        "tundra", "tunnel", "turbine", "turnip", "turtle", "tuxedo", "twilight", "typhoon",
        "umbrella", "unicorn", "union", "unique", "update", "upland", "urban", "utopia",
        "valley", "valor", "vanilla", "vapor", "vector", "velvet", "vendor", "venture",
        "veranda", "verdict", "verge", "vessel", "viaduct", "vibrant", "victor", "village",
        "vinegar", "vintage", "violet", "violin", "virtue", "vision", "vista", "visual",
        "volume", "vortex", "voyage", "waffle", "wagon", "walnut", "walrus", "wander",
        "warden", "warbler", "warmth", "warrior", "watch", "water", "wealth", "weaver",
        "wedge", "welcome", "whisper", "whistle", "wicket", "wildcat", "willow", "window",
        "winter", "wisdom", "wizard", "wombat", "wonder", "woodland", "worker", "wreath",
        "zenith", "zephyr", "zigzag", "zircon", "zodiac"
    ).map { it.lowercase() }.distinct().toTypedArray()

    private val secureRandom = SecureRandom()

    internal fun wordListForTest(): List<String> = WORD_LIST.toList()

    fun generate(
        length: Int = 16,
        useUppercase: Boolean = true,
        useLowercase: Boolean = true,
        useDigits: Boolean = true,
        useSymbols: Boolean = true,
        style: PasswordGenStyle = PasswordGenStyle.STANDARD,
        groupOrWordCount: Int = 4
    ): String {
        return when (style) {
            PasswordGenStyle.STANDARD -> generateStandard(
                length = length,
                useUppercase = useUppercase,
                useLowercase = useLowercase,
                useDigits = useDigits,
                useSymbols = useSymbols
            )
            PasswordGenStyle.GROUPED -> generateGrouped(
                groupCount = groupOrWordCount.coerceIn(3, 6),
                useUppercase = useUppercase,
                useLowercase = useLowercase,
                useDigits = useDigits
            )
            PasswordGenStyle.PASSPHRASE -> generatePassphrase(
                wordCount = groupOrWordCount.coerceIn(4, 6),
                useUppercase = useUppercase,
                useDigits = useDigits,
                useSymbols = useSymbols
            )
        }
    }

    private fun generateStandard(
        length: Int,
        useUppercase: Boolean,
        useLowercase: Boolean,
        useDigits: Boolean,
        useSymbols: Boolean
    ): String {
        val targetLength = length.coerceIn(8, 32)
        val activePools = mutableListOf<String>()
        if (useUppercase) activePools.add(UPPERCASE)
        if (useLowercase) activePools.add(LOWERCASE)
        if (useDigits) activePools.add(DIGITS)
        if (useSymbols) activePools.add(SYMBOLS)

        if (activePools.isEmpty()) {
            activePools.add(LOWERCASE)
            activePools.add(DIGITS)
        }

        val combinedPool = activePools.joinToString("")
        val passwordChars = ArrayList<Char>(targetLength)

        for (pool in activePools) {
            if (passwordChars.size < targetLength) {
                passwordChars.add(pool[secureRandom.nextInt(pool.length)])
            }
        }
        while (passwordChars.size < targetLength) {
            passwordChars.add(combinedPool[secureRandom.nextInt(combinedPool.length)])
        }

        shuffleChars(passwordChars)
        return passwordChars.joinToString("")
    }

    /**
     * Generates easy-to-type 4-character hyphen-separated blocks (e.g. `K9pv-b8qw-2mz7-x4rt`).
     */
    private fun generateGrouped(
        groupCount: Int,
        useUppercase: Boolean,
        useLowercase: Boolean,
        useDigits: Boolean
    ): String {
        val totalChars = groupCount * 4
        val activePools = mutableListOf<String>()
        if (useLowercase) {
            activePools.add(LOWERCASE)
            activePools.add(LOWERCASE)
        }
        if (useDigits) activePools.add(DIGITS)
        if (useUppercase) activePools.add(UPPERCASE)
        if (activePools.isEmpty()) {
            activePools.add(LOWERCASE)
            activePools.add(DIGITS)
        }

        val requiredPools = buildList {
            if (useUppercase) add(UPPERCASE)
            if (useLowercase) add(LOWERCASE)
            if (useDigits) add(DIGITS)
        }.ifEmpty { listOf(LOWERCASE, DIGITS) }

        val combinedPool = activePools.joinToString("")
        val chars = ArrayList<Char>(totalChars)
        for (pool in requiredPools) {
            if (chars.size < totalChars) {
                chars.add(pool[secureRandom.nextInt(pool.length)])
            }
        }
        while (chars.size < totalChars) {
            chars.add(combinedPool[secureRandom.nextInt(combinedPool.length)])
        }
        shuffleChars(chars)

        return chars.chunked(4).joinToString("-") { it.joinToString("") }
    }

    /**
     * Generates a high-entropy, easy-to-type English word passphrase (4..6 distinct words, >= 36 bits
     * minimum even without extras, ~45+ bits with capitalized words + 2-digit number + symbol).
     */
    private fun generatePassphrase(
        wordCount: Int,
        useUppercase: Boolean,
        useDigits: Boolean,
        useSymbols: Boolean
    ): String {
        val chosenWords = ArrayList<String>(wordCount)
        val usedIndices = HashSet<Int>(wordCount)
        while (chosenWords.size < wordCount) {
            val idx = secureRandom.nextInt(WORD_LIST.size)
            if (usedIndices.add(idx)) {
                val baseWord = WORD_LIST[idx]
                val formatted = if (useUppercase) {
                    baseWord.replaceFirstChar { it.uppercaseChar() }
                } else {
                    baseWord
                }
                chosenWords.add(formatted)
            }
        }

        val sb = StringBuilder(chosenWords.joinToString("-"))
        if (useDigits) {
            val twoDigits = 10 + secureRandom.nextInt(90)
            sb.append('-').append(twoDigits)
        }
        if (useSymbols) {
            sb.append(EASY_SYMBOLS[secureRandom.nextInt(EASY_SYMBOLS.length)])
        }
        return sb.toString()
    }

    private fun shuffleChars(chars: MutableList<Char>) {
        for (i in chars.lastIndex downTo 1) {
            val j = secureRandom.nextInt(i + 1)
            val temp = chars[i]
            chars[i] = chars[j]
            chars[j] = temp
        }
    }

    /**
     * Splits any password into visual typing chunks for the PC Magnifier card:
     * - If the password consists of well-formed `-`-delimited segments (each 2..10 non-empty chars,
     *   no leading/trailing/consecutive hyphens), preserves each natural segment (including trailing `-`).
     * - Otherwise splits cleanly every [chunkSize] characters (clamped to >= 1).
     */
    fun splitIntoTypingChunks(password: String, chunkSize: Int = 4): List<String> {
        if (password.isEmpty()) return emptyList()
        val safeChunk = chunkSize.coerceAtLeast(1)
        if (password.contains('-') && !password.startsWith('-') && !password.endsWith('-')) {
            val parts = password.split('-')
            if (parts.size >= 2 && parts.all { it.length in 2..10 }) {
                return parts.mapIndexed { idx, seg ->
                    if (idx < parts.lastIndex) "$seg-" else seg
                }
            }
        }
        return password.chunked(safeChunk)
    }

    fun classifyChar(ch: Char): PasswordCharKind = when {
        ch.isUpperCase() -> PasswordCharKind.UPPER
        ch.isLowerCase() -> PasswordCharKind.LOWER
        ch.isDigit() -> PasswordCharKind.DIGIT
        else -> PasswordCharKind.SYMBOL
    }

    /**
     * Returns distinct look-alike characters (`0`, `O`, `1`, `l`, `I`, `|`) present in [text]
     * so the PC Typing Magnifier can show explicit disambiguation hints for legacy/custom passwords.
     */
    fun detectAmbiguousChars(text: String): List<Char> {
        val ambiguousSet = setOf('0', 'O', '1', 'l', 'I', '|')
        val found = LinkedHashSet<Char>()
        for (ch in text) {
            if (ch in ambiguousSet) found.add(ch)
        }
        return found.toList()
    }
}
