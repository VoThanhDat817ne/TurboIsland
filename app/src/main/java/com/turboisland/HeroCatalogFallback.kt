package com.turboisland

object HeroCatalogFallback {
    private val NAMES = mapOf(
        105 to "Toro", 106 to "Krixi", 107 to "Zephys", 108 to "Gildur", 109 to "Veera",
        110 to "Kahlii", 111 to "Violet", 112 to "Yorn", 113 to "Chaugnar", 114 to "Omega",
        115 to "Jinna", 116 to "Butterfly", 117 to "Ormarr", 118 to "Alice", 119 to "Mganga",
        120 to "Mina", 121 to "Marja", 123 to "Maloch", 124 to "Ignis", 126 to "Taara",
        127 to "Azzen'Ka", 128 to "Lữ Bố", 129 to "Triệu Vân", 130 to "Airi", 131 to "Murad",
        132 to "Hayate", 133 to "Valhein", 134 to "Skud", 135 to "Thane", 136 to "Ilumia",
        137 to "Paine", 139 to "Kil'Groth", 140 to "Superman", 141 to "Lauriel", 142 to "Natalya",
        144 to "Kriknak", 146 to "Zill", 148 to "Preyta", 149 to "Xeniel", 150 to "Nakroth",
        152 to "Điêu Thuyền", 153 to "Kaine", 154 to "Yena", 156 to "Aleister", 157 to "Raz",
        162 to "Krizzix", 163 to "Ryoma", 166 to "Arthur", 167 to "Ngộ Không", 168 to "Lumburr",
        169 to "Slimz", 170 to "Moren", 171 to "Cresht", 173 to "Fennik", 174 to "Tel'Annas",
        175 to "Grakk", 177 to "Lindis", 180 to "Max", 184 to "Helen", 186 to "TeeMee",
        187 to "Arum", 189 to "Rourke", 190 to "Tulen", 191 to "Liliana", 192 to "Wisp",
        193 to "Amily", 194 to "Omen", 195 to "Roxie", 196 to "Elsu", 199 to "Eland'orr",
        501 to "Tel'Annas", 502 to "Astrid", 503 to "Zuka", 504 to "Wonder Woman", 505 to "The Flash",
        506 to "Baldum", 507 to "Annette", 508 to "Richter", 509 to "Y'bneth", 510 to "Liliana",
        511 to "Quillen", 512 to "Richter", 513 to "Zata", 514 to "Roxie", 515 to "Richter",
        518 to "Quillen", 519 to "Sephera", 520 to "Veres", 521 to "Florentino", 522 to "Errol",
        523 to "D'Arcy", 524 to "Capheny", 525 to "Hayate", 526 to "Enzo", 527 to "Sephera",
        528 to "Qi", 529 to "Volkath", 530 to "Zip", 531 to "Keera", 532 to "Dirak",
        533 to "Aoi", 534 to "Dextra", 535 to "Sinestrea", 536 to "Aoi", 537 to "Allain",
        538 to "Iggy", 539 to "Lorion", 540 to "Bright", 541 to "Bonnie", 542 to "Tachi",
        543 to "Aya", 544 to "Yue", 545 to "Yan", 546 to "Teeri", 547 to "Erin",
        548 to "Bijan", 549 to "Ming", 550 to "Biron", 551 to "Bolt Baron", 552 to "Heino",
        553 to "Dolia", 554 to "Billow", 597 to "Stuart", 598 to "Charlotte", 599 to "Kaine"
    )

    fun nameFor(heroId: Int): String = NAMES[heroId] ?: "Tướng #$heroId"
}
