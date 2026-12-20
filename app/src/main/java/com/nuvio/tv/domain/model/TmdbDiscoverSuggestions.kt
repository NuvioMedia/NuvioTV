package com.nuvio.tv.domain.model

/**
 * Ready-made picks for the TMDB Discover filters. TMDB has no endpoints to list networks, studios, themes or
 * well-known people, so common ones are offered here, per tab where it makes sense; anything else is found with
 * the search box. Every id was checked against TMDB.
 */
object TmdbDiscoverSuggestions {
    /** Shown first in the Language list; the rest follow in alphabetical order. */
    val LANGUAGES = listOf("en", "ja", "ko", "zh", "hi", "fr", "es", "de", "it", "pt", "sv", "da", "no", "tr", "th", "ru")
    /** Every original language TMDB knows (its /configuration/languages, without "xx", no language). */
    val ALL_LANGUAGES = listOf(
        "aa", "ab", "ae", "af", "ak", "am", "an", "ar", "as", "av", "ay", "az", "ba", "be", "bg", "bi", "bm", "bn",
        "bo", "br", "bs", "ca", "ce", "ch", "cn", "co", "cr", "cs", "cu", "cv", "cy", "da", "de", "dv", "dz", "ee",
        "el", "en", "eo", "es", "et", "eu", "fa", "ff", "fi", "fj", "fo", "fr", "fy", "ga", "gd", "gl", "gn", "gu",
        "gv", "ha", "he", "hi", "ho", "hr", "ht", "hu", "hy", "hz", "ia", "id", "ie", "ig", "ii", "ik", "io", "is",
        "it", "iu", "ja", "jv", "ka", "kg", "ki", "kj", "kk", "kl", "km", "kn", "ko", "kr", "ks", "ku", "kv", "kw",
        "ky", "la", "lb", "lg", "li", "ln", "lo", "lt", "lu", "lv", "mg", "mh", "mi", "mk", "ml", "mn", "mo", "mr",
        "ms", "mt", "my", "na", "nb", "nd", "ne", "ng", "nl", "nn", "no", "nr", "nv", "ny", "oc", "oj", "om", "or",
        "os", "pa", "pi", "pl", "ps", "pt", "qu", "rm", "rn", "ro", "ru", "rw", "sa", "sc", "sd", "se", "sg", "sh",
        "si", "sk", "sl", "sm", "sn", "so", "sq", "sr", "ss", "st", "su", "sv", "sw", "ta", "te", "tg", "th", "ti",
        "tk", "tl", "tn", "to", "tr", "ts", "tt", "tw", "ty", "ug", "uk", "ur", "uz", "ve", "vi", "vo", "wa", "wo",
        "xh", "yi", "yo", "za", "zh", "zu"
    )
    /** Every country TMDB knows (its /configuration/countries), including former ones such as the Soviet Union. */
    val ALL_COUNTRIES = listOf(
        "AD", "AE", "AF", "AG", "AI", "AL", "AM", "AN", "AO", "AQ", "AR", "AS", "AT", "AU", "AW", "AZ", "BA", "BB",
        "BD", "BE", "BF", "BG", "BH", "BI", "BJ", "BM", "BN", "BO", "BR", "BS", "BT", "BU", "BV", "BW", "BY", "BZ",
        "CA", "CC", "CD", "CF", "CG", "CH", "CI", "CK", "CL", "CM", "CN", "CO", "CR", "CS", "CU", "CV", "CX", "CY",
        "CZ", "DE", "DJ", "DK", "DM", "DO", "DZ", "EC", "EE", "EG", "EH", "ER", "ES", "ET", "FI", "FJ", "FK", "FM",
        "FO", "FR", "GA", "GB", "GD", "GE", "GF", "GH", "GI", "GL", "GM", "GN", "GP", "GQ", "GR", "GS", "GT", "GU",
        "GW", "GY", "HK", "HM", "HN", "HR", "HT", "HU", "ID", "IE", "IL", "IN", "IO", "IQ", "IR", "IS", "IT", "JM",
        "JO", "JP", "KE", "KG", "KH", "KI", "KM", "KN", "KP", "KR", "KW", "KY", "KZ", "LA", "LB", "LC", "LI", "LK",
        "LR", "LS", "LT", "LU", "LV", "LY", "MA", "MC", "MD", "ME", "MG", "MH", "MK", "ML", "MM", "MN", "MO", "MP",
        "MQ", "MR", "MS", "MT", "MU", "MV", "MW", "MX", "MY", "MZ", "NA", "NC", "NE", "NF", "NG", "NI", "NL", "NO",
        "NP", "NR", "NU", "NZ", "OM", "PA", "PE", "PF", "PG", "PH", "PK", "PL", "PM", "PN", "PR", "PS", "PT", "PW",
        "PY", "QA", "RE", "RO", "RS", "RU", "RW", "SA", "SB", "SC", "SD", "SE", "SG", "SH", "SI", "SJ", "SK", "SL",
        "SM", "SN", "SO", "SR", "SS", "ST", "SU", "SV", "SY", "SZ", "TC", "TD", "TF", "TG", "TH", "TJ", "TK", "TL",
        "TM", "TN", "TO", "TP", "TR", "TT", "TV", "TW", "TZ", "UA", "UG", "UM", "US", "UY", "UZ", "VA", "VC", "VE",
        "VG", "VI", "VN", "VU", "WF", "WS", "XC", "XG", "XI", "XK", "YE", "YT", "YU", "ZA", "ZM", "ZR", "ZW"
    )
    /** Shown first in the Country list; the rest follow in alphabetical order. */
    val COUNTRIES = listOf("US", "GB", "JP", "KR", "CN", "IN", "FR", "ES", "DE", "IT", "CA", "AU", "BR", "MX", "SE", "DK", "TR")

    /** TMDB has no network search endpoint, so the common ones are offered directly: these for Shows. */
    val SHOW_NETWORKS = listOf(
        TmdbDiscoverEntity(213, "Netflix"),
        TmdbDiscoverEntity(49, "HBO"),
        TmdbDiscoverEntity(3186, "HBO Max"),
        TmdbDiscoverEntity(2739, "Disney+"),
        TmdbDiscoverEntity(1024, "Prime Video"),
        TmdbDiscoverEntity(2552, "Apple TV"),
        TmdbDiscoverEntity(453, "Hulu"),
        TmdbDiscoverEntity(4330, "Paramount+"),
        TmdbDiscoverEntity(3353, "Peacock"),
        TmdbDiscoverEntity(174, "AMC"),
        TmdbDiscoverEntity(88, "FX"),
        TmdbDiscoverEntity(67, "Showtime"),
        TmdbDiscoverEntity(318, "Starz"),
        TmdbDiscoverEntity(6, "NBC"),
        TmdbDiscoverEntity(2, "ABC"),
        TmdbDiscoverEntity(16, "CBS"),
        TmdbDiscoverEntity(19, "FOX"),
        TmdbDiscoverEntity(4, "BBC One"),
        TmdbDiscoverEntity(1112, "Crunchyroll")
    )

    /** Japanese broadcasters and streamers that carry anime. */
    val ANIME_NETWORKS = listOf(
        TmdbDiscoverEntity(614, "Tokyo MX"),
        TmdbDiscoverEntity(98, "TV Tokyo"),
        TmdbDiscoverEntity(173, "AT-X"),
        TmdbDiscoverEntity(1, "Fuji TV"),
        TmdbDiscoverEntity(160, "TBS"),
        TmdbDiscoverEntity(103, "TV Asahi"),
        TmdbDiscoverEntity(94, "MBS"),
        TmdbDiscoverEntity(57, "Nippon TV"),
        TmdbDiscoverEntity(213, "Netflix"),
        TmdbDiscoverEntity(1112, "Crunchyroll"),
        TmdbDiscoverEntity(1024, "Prime Video"),
        TmdbDiscoverEntity(2739, "Disney+")
    )

    /** Well-known film studios; any other company can be found with search. */
    val MOVIE_STUDIOS = listOf(
        TmdbDiscoverEntity(420, "Marvel Studios"),
        TmdbDiscoverEntity(429, "DC"),
        TmdbDiscoverEntity(1, "Lucasfilm"),
        TmdbDiscoverEntity(3, "Pixar"),
        TmdbDiscoverEntity(2, "Walt Disney Pictures"),
        TmdbDiscoverEntity(521, "DreamWorks Animation"),
        TmdbDiscoverEntity(6704, "Illumination"),
        TmdbDiscoverEntity(2251, "Sony Pictures Animation"),
        TmdbDiscoverEntity(174, "Warner Bros. Pictures"),
        TmdbDiscoverEntity(33, "Universal Pictures"),
        TmdbDiscoverEntity(4, "Paramount Pictures"),
        TmdbDiscoverEntity(5, "Columbia Pictures"),
        TmdbDiscoverEntity(127928, "20th Century Studios"),
        TmdbDiscoverEntity(25, "20th Century Fox"),
        TmdbDiscoverEntity(21, "Metro-Goldwyn-Mayer"),
        TmdbDiscoverEntity(12, "New Line Cinema"),
        TmdbDiscoverEntity(1632, "Lionsgate"),
        TmdbDiscoverEntity(923, "Legendary Pictures"),
        TmdbDiscoverEntity(56, "Amblin Entertainment"),
        TmdbDiscoverEntity(41077, "A24"),
        TmdbDiscoverEntity(3172, "Blumhouse"),
        TmdbDiscoverEntity(90733, "NEON"),
        TmdbDiscoverEntity(10146, "Focus Features"),
        TmdbDiscoverEntity(127929, "Searchlight Pictures"),
        TmdbDiscoverEntity(43, "Fox Searchlight"),
        TmdbDiscoverEntity(81, "Plan B"),
        TmdbDiscoverEntity(10342, "Studio Ghibli")
    )

    /** Production companies behind many TV shows. */
    val SHOW_STUDIOS = listOf(
        TmdbDiscoverEntity(1957, "Warner Bros. Television"),
        TmdbDiscoverEntity(11073, "Sony Pictures Television"),
        TmdbDiscoverEntity(26727, "Universal Television"),
        TmdbDiscoverEntity(236166, "20th Television"),
        TmdbDiscoverEntity(236613, "ABC Signature"),
        TmdbDiscoverEntity(210099, "Amazon MGM Studios"),
        TmdbDiscoverEntity(3268, "HBO"),
        TmdbDiscoverEntity(194232, "Apple Studios"),
        TmdbDiscoverEntity(28523, "Lionsgate Television"),
        TmdbDiscoverEntity(80893, "BBC Studios"),
        TmdbDiscoverEntity(86418, "Studio Dragon"),
        TmdbDiscoverEntity(420, "Marvel Studios"),
        TmdbDiscoverEntity(1, "Lucasfilm"),
        TmdbDiscoverEntity(38679, "Marvel Television"),
        TmdbDiscoverEntity(11461, "Bad Robot"),
        TmdbDiscoverEntity(41077, "A24"),
        TmdbDiscoverEntity(68884, "Blumhouse Television"),
        TmdbDiscoverEntity(7671, "Amblin Television"),
        TmdbDiscoverEntity(27711, "Berlanti Productions"),
        TmdbDiscoverEntity(34209, "Shondaland"),
        TmdbDiscoverEntity(35504, "Chuck Lorre Productions"),
        TmdbDiscoverEntity(1756, "Broadway Video"),
        TmdbDiscoverEntity(18939, "Hat Trick Productions"),
        TmdbDiscoverEntity(121813, "Fremantle"),
        TmdbDiscoverEntity(7899, "Cartoon Network Studios"),
        TmdbDiscoverEntity(42141, "DreamWorks Animation Television"),
        TmdbDiscoverEntity(4152, "Titmouse"),
        TmdbDiscoverEntity(6759, "Adult Swim")
    )

    /** Anime studios. */
    val ANIME_STUDIOS = listOf(
        TmdbDiscoverEntity(10342, "Studio Ghibli"),
        TmdbDiscoverEntity(5542, "Toei Animation"),
        TmdbDiscoverEntity(21444, "MAPPA"),
        TmdbDiscoverEntity(5438, "Kyoto Animation"),
        TmdbDiscoverEntity(3464, "Madhouse"),
        TmdbDiscoverEntity(2849, "Bones"),
        TmdbDiscoverEntity(5887, "ufotable"),
        TmdbDiscoverEntity(31058, "Wit Studio"),
        TmdbDiscoverEntity(529, "Production I.G")
    )

    /** Common TMDB keywords for films; more can be found with search. */
    val MOVIE_THEMES = listOf(
        TmdbDiscoverEntity(818, "Based on a book"),
        TmdbDiscoverEntity(9672, "Based on a true story"),
        TmdbDiscoverEntity(9717, "Based on a comic"),
        TmdbDiscoverEntity(9715, "Superhero"),
        TmdbDiscoverEntity(4379, "Time travel"),
        TmdbDiscoverEntity(4565, "Dystopia"),
        TmdbDiscoverEntity(4458, "Post-apocalyptic"),
        TmdbDiscoverEntity(12377, "Zombie"),
        TmdbDiscoverEntity(3133, "Vampire"),
        TmdbDiscoverEntity(10714, "Serial killer"),
        TmdbDiscoverEntity(10051, "Heist"),
        TmdbDiscoverEntity(9748, "Revenge"),
        TmdbDiscoverEntity(10349, "Survival"),
        TmdbDiscoverEntity(9882, "Space"),
        TmdbDiscoverEntity(9951, "Alien"),
        TmdbDiscoverEntity(310, "Artificial intelligence"),
        TmdbDiscoverEntity(12190, "Cyberpunk"),
        TmdbDiscoverEntity(2343, "Magic"),
        TmdbDiscoverEntity(12554, "Dragon"),
        TmdbDiscoverEntity(779, "Martial arts"),
        TmdbDiscoverEntity(470, "Spy"),
        TmdbDiscoverEntity(10410, "Conspiracy"),
        TmdbDiscoverEntity(12565, "Psychological thriller"),
        TmdbDiscoverEntity(207046, "Murder mystery"),
        TmdbDiscoverEntity(12570, "Whodunit"),
        TmdbDiscoverEntity(3358, "Haunted house"),
        TmdbDiscoverEntity(163053, "Found footage"),
        TmdbDiscoverEntity(10683, "Coming of age"),
        TmdbDiscoverEntity(6270, "High school"),
        TmdbDiscoverEntity(6075, "Sports"),
        TmdbDiscoverEntity(5565, "Biography"),
        TmdbDiscoverEntity(33722, "True crime"),
        TmdbDiscoverEntity(33519, "Courtroom"),
        TmdbDiscoverEntity(15060, "Period drama"),
        TmdbDiscoverEntity(1415, "Small town"),
        TmdbDiscoverEntity(7312, "Road trip"),
        TmdbDiscoverEntity(207317, "Christmas"),
        TmdbDiscoverEntity(11800, "Mockumentary")
    )

    /** Common TMDB keywords for TV shows. */
    val SHOW_THEMES = listOf(
        TmdbDiscoverEntity(193171, "Sitcom"),
        TmdbDiscoverEntity(9706, "Anthology"),
        TmdbDiscoverEntity(268067, "Police procedural"),
        TmdbDiscoverEntity(208788, "Medical drama"),
        TmdbDiscoverEntity(222517, "Legal drama"),
        TmdbDiscoverEntity(193400, "Teen drama"),
        TmdbDiscoverEntity(12279, "Family drama"),
        TmdbDiscoverEntity(210605, "Workplace comedy"),
        TmdbDiscoverEntity(156203, "Sketch comedy"),
        TmdbDiscoverEntity(3741, "Talk show"),
        TmdbDiscoverEntity(33722, "True crime"),
        TmdbDiscoverEntity(703, "Detective"),
        TmdbDiscoverEntity(6152, "Supernatural"),
        TmdbDiscoverEntity(9715, "Superhero"),
        TmdbDiscoverEntity(15060, "Period drama"),
        TmdbDiscoverEntity(818, "Based on a book"),
        TmdbDiscoverEntity(9717, "Based on a comic"),
        TmdbDiscoverEntity(9672, "Based on a true story"),
        TmdbDiscoverEntity(4379, "Time travel"),
        TmdbDiscoverEntity(10714, "Serial killer"),
        TmdbDiscoverEntity(9748, "Revenge"),
        TmdbDiscoverEntity(6270, "High school"),
        TmdbDiscoverEntity(10683, "Coming of age"),
        TmdbDiscoverEntity(6075, "Sports"),
        TmdbDiscoverEntity(2343, "Magic"),
        TmdbDiscoverEntity(3133, "Vampire"),
        TmdbDiscoverEntity(12377, "Zombie"),
        TmdbDiscoverEntity(4565, "Dystopia"),
        TmdbDiscoverEntity(9951, "Alien"),
        TmdbDiscoverEntity(10410, "Conspiracy"),
        TmdbDiscoverEntity(470, "Spy"),
        TmdbDiscoverEntity(779, "Martial arts"),
        TmdbDiscoverEntity(207046, "Murder mystery"),
        TmdbDiscoverEntity(1415, "Small town"),
        TmdbDiscoverEntity(10349, "Survival"),
        TmdbDiscoverEntity(11800, "Mockumentary")
    )

    /** Common TMDB keywords for anime. */
    val ANIME_THEMES = listOf(
        TmdbDiscoverEntity(13141, "Based on a manga"),
        TmdbDiscoverEntity(319900, "Based on a light novel"),
        TmdbDiscoverEntity(207826, "Shounen"),
        TmdbDiscoverEntity(195668, "Seinen"),
        TmdbDiscoverEntity(206437, "Shoujo"),
        TmdbDiscoverEntity(229074, "Josei"),
        TmdbDiscoverEntity(237451, "Isekai"),
        TmdbDiscoverEntity(9914, "Slice of life"),
        TmdbDiscoverEntity(10046, "Mecha"),
        TmdbDiscoverEntity(10873, "School"),
        TmdbDiscoverEntity(6152, "Supernatural"),
        TmdbDiscoverEntity(2343, "Magic"),
        TmdbDiscoverEntity(170362, "Fantasy world"),
        TmdbDiscoverEntity(5484, "Reincarnation"),
        TmdbDiscoverEntity(9194, "Harem"),
        TmdbDiscoverEntity(292887, "Magical girl"),
        TmdbDiscoverEntity(15001, "Demon"),
        TmdbDiscoverEntity(6075, "Sports"),
        TmdbDiscoverEntity(779, "Martial arts"),
        TmdbDiscoverEntity(287664, "Idol"),
        TmdbDiscoverEntity(214532, "School club"),
        TmdbDiscoverEntity(283297, "Music"),
        TmdbDiscoverEntity(1462, "Samurai"),
        TmdbDiscoverEntity(10278, "Ninja"),
        TmdbDiscoverEntity(4458, "Post-apocalyptic"),
        TmdbDiscoverEntity(4565, "Dystopia"),
        TmdbDiscoverEntity(703, "Detective"),
        TmdbDiscoverEntity(3133, "Vampire"),
        TmdbDiscoverEntity(4379, "Time travel"),
        TmdbDiscoverEntity(12190, "Cyberpunk"),
        TmdbDiscoverEntity(10349, "Survival"),
        TmdbDiscoverEntity(9748, "Revenge"),
        TmdbDiscoverEntity(10292, "Gore"),
        TmdbDiscoverEntity(1918, "Cooking")
    )

    /** Directors, producers, writers, composers and voice actors behind many anime films. */
    val ANIME_PEOPLE = listOf(
        TmdbDiscoverEntity(608, "Hayao Miyazaki · Directing", imagePath = "/ouhjt9KugzhWtdEyBPipihB3ic8.jpg"),
        TmdbDiscoverEntity(77921, "Hideaki Anno · Directing", imagePath = "/AfV9h1RW6uALpx751APdUoX8ONc.jpg"),
        TmdbDiscoverEntity(74091, "Makoto Shinkai · Directing", imagePath = "/z8TN4Nkmhem6XqcnH2jMn5Ayf97.jpg"),
        TmdbDiscoverEntity(81718, "Mamoru Hosoda · Directing", imagePath = "/MBrgo5yaOdV454lUgDJsqvbdxP.jpg"),
        TmdbDiscoverEntity(628, "Isao Takahata · Directing", imagePath = "/qbvnGLByh0N9ni7gZSREIgvO1sM.jpg"),
        TmdbDiscoverEntity(40333, "Satoshi Kon · Directing", imagePath = "/b7Oqg1bjS0e2iEzEjYWnsyVVagt.jpg"),
        TmdbDiscoverEntity(12180, "Mamoru Oshii · Directing", imagePath = "/zKno06IDV6PIa8oUI9RmToVIPPC.jpg"),
        TmdbDiscoverEntity(185, "Katsuhiro Otomo · Directing", imagePath = "/hMxQlQa0cKLx086va8KDIyOdxO1.jpg"),
        TmdbDiscoverEntity(93107, "Masaaki Yuasa · Directing", imagePath = "/c8w5a2ExhnRPV3lN4D2CvOwGQJT.jpg"),
        TmdbDiscoverEntity(1072778, "Naoko Yamada · Directing", imagePath = "/28CWDjOjjZmbfXD2m7VuOF0w7F0.jpg"),
        TmdbDiscoverEntity(144476, "Hiromasa Yonebayashi · Directing", imagePath = "/bV0Xg5JHzTdcCDaLX7fKHn3gYH2.jpg"),
        TmdbDiscoverEntity(1414, "Goro Miyazaki · Directing", imagePath = "/9NapAMlmo6weZKW56KfkgzXrQZt.jpg"),
        TmdbDiscoverEntity(239858, "Sunao Katabuchi · Directing", imagePath = "/eURX76p8cGD9gEwMDoCZkG4ri5Y.jpg"),
        TmdbDiscoverEntity(56342, "Shinichiro Watanabe · Directing", imagePath = "/AptCCXOt0n4pnTjvFau8GtFyysh.jpg"),
        TmdbDiscoverEntity(79737, "Yoshiyuki Tomino · Directing", imagePath = "/hJpWtnhr5vJjiKgomUBq6Pjqg4j.jpg"),
        TmdbDiscoverEntity(56339, "Yoshiaki Kawajiri · Directing", imagePath = "/nre4oIwHX9k2sIcfRh5zSP62MWl.jpg"),
        TmdbDiscoverEntity(183, "Koji Morimoto · Directing", imagePath = "/huMsV4DE0D2pcBIvklMBtwOwDZA.jpg"),
        TmdbDiscoverEntity(77923, "Kazuya Tsurumaki · Directing", imagePath = "/vhf9zmNK3HcDkB0fH3RULJoCU9b.jpg"),
        TmdbDiscoverEntity(56340, "Takeshi Koike · Directing", imagePath = "/9upjNNYNJW5NU6Ta8l26mGJZn2l.jpg"),
        TmdbDiscoverEntity(109191, "Hiroyuki Imaishi · Directing", imagePath = "/w9KUjp3eWsZwtDRrA4sOvyne5IS.jpg"),
        TmdbDiscoverEntity(16137, "Kenji Kamiyama · Directing", imagePath = "/1irWT1aUVYdeoZCtnxNVS9wfrks.jpg"),
        TmdbDiscoverEntity(70100, "Shinji Aramaki · Directing", imagePath = "/wQRb6WeatX25rUjSSeLK31At4m4.jpg"),
        TmdbDiscoverEntity(81495, "Keiichi Hara · Directing", imagePath = "/8ormRfEq9wIpxVOGNrbPWw9DD81.jpg"),
        TmdbDiscoverEntity(555094, "Akiyuki Shinbo · Directing", imagePath = "/qnxNxYp4aSUuzLCxjsQ3JUiQ5Cs.jpg"),
        TmdbDiscoverEntity(1144885, "Yuzuru Tachikawa · Directing", imagePath = "/bosjVUAL6mVC7D58w9YxuP2reDw.jpg"),
        TmdbDiscoverEntity(1243962, "Tatsuyuki Nagai · Directing", imagePath = "/xbeq2qxwjjuJVs2FVvDoP91wjup.jpg"),
        TmdbDiscoverEntity(131564, "Yasuhiro Yoshiura · Directing", imagePath = "/enmbnH1vUrJIUoREmvvj281ppuo.jpg"),
        TmdbDiscoverEntity(1417, "Toshio Suzuki · Production", imagePath = "/h8KzdSl5kIHgXputSBhxDZ1CA1g.jpg"),
        TmdbDiscoverEntity(237364, "Genki Kawamura · Writing", imagePath = "/lYiWJdjiib6b6uhiPfX9eU0bOGX.jpg"),
        TmdbDiscoverEntity(1257117, "Mari Okada · Writing", imagePath = "/mfq0VCH3tWJGOUGk1ivtyBH1wz3.jpg"),
        TmdbDiscoverEntity(636, "Joe Hisaishi · Sound", imagePath = "/xmDT8LoDPIyV4f7Q2yPwETSey6k.jpg"),
        TmdbDiscoverEntity(186, "Yoko Kanno · Sound", imagePath = "/6ArCsK3oHUMvJF4KJNw9HglttFt.jpg"),
        TmdbDiscoverEntity(1208426, "Hiroyuki Sawano · Sound", imagePath = "/gV1lO7MjMso31nQ9NiLGtsdSYgZ.jpg"),
        TmdbDiscoverEntity(65510, "Mayumi Tanaka · Acting", imagePath = "/by4t1tYtEXsfbFj9TvOjozBmQla.jpg"),
        TmdbDiscoverEntity(119143, "Kana Hanazawa · Acting", imagePath = "/mXdG6dBVQPJE7c1bnN72DHigP6F.jpg"),
        TmdbDiscoverEntity(149894, "Yuki Kaji · Acting", imagePath = "/8wKdPV11IwowfwoqGqMMNt9hmp6.jpg"),
        TmdbDiscoverEntity(93803, "Mamoru Miyano · Acting", imagePath = "/nuok8ueG7k9hPZ09Tpr8e7Qn0ah.jpg"),
        TmdbDiscoverEntity(93801, "Hiroshi Kamiya · Acting", imagePath = "/5aAAOlQ2hW5EqEQOzk4UeroxcTN.jpg"),
        TmdbDiscoverEntity(135524, "Kenjiro Tsuda · Acting", imagePath = "/yFpSPNHqYN4rdRiVpVaYmqXMkmi.jpg"),
        TmdbDiscoverEntity(1492982, "Rie Takahashi · Acting", imagePath = "/aeB7z0cBTASdjKOjQriBAO6hYq4.jpg")
    )
}
