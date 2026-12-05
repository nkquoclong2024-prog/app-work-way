import type {
  Difficulty,
  PartOfSpeech,
  TargetLanguageCode,
} from "@wordway/contracts";

export interface OfficialSeedSpec {
  readonly seedId: string;
  readonly targetLanguage: TargetLanguageCode;
  readonly term: string;
  readonly sense: string;
  readonly partOfSpeech: PartOfSpeech;
  readonly phonetic: string;
  readonly topic: string;
  readonly difficulty: Difficulty;
  readonly photoSlug: string;
}

type RawSeedTuple = readonly [
  term: string,
  sense: string,
  partOfSpeech: PartOfSpeech,
  phonetic: string,
  topic: string,
  difficulty: Difficulty,
];

const EN_SEEDS: readonly RawSeedTuple[] = [
  ["iced coffee", "cà phê đá", "noun", "/aɪst ˈkɒfi/", "cafe", "A1"],
  ["croissant", "bánh sừng bò", "noun", "/ˈkwæsɒ̃/", "food", "A2"],
  ["boarding pass", "thẻ lên máy bay", "noun", "/ˈbɔːrdɪŋ pæs/", "travel", "A2"],
  ["receipt", "hóa đơn mua hàng", "noun", "/rɪˈsiːt/", "shopping", "A2"],
  ["crosswalk", "vạch sang đường", "noun", "/ˈkrɒswɔːk/", "transport", "A2"],
  ["tumbler", "bình giữ nhiệt", "noun", "/ˈtʌmblər/", "daily", "B1"],
  ["menu board", "bảng thực đơn", "noun", "/ˈmenjuː bɔːrd/", "cafe", "A1"],
  ["luggage rack", "giá để hành lý", "noun", "/ˈlʌɡɪdʒ ræk/", "travel", "B1"],
  ["checkout counter", "quầy thanh toán", "noun", "/ˈtʃekaʊt ˈkaʊntər/", "shopping", "A2"],
  ["platform sign", "biển báo sân ga", "noun", "/ˈplætfɔːrm saɪn/", "transport", "A2"],
  ["avocado toast", "bánh mì nướng bơ", "noun", "/ˌævəˈkɑːdoʊ toʊst/", "food", "B1"],
  ["key card", "thẻ từ phòng khách sạn", "noun", "/kiː kɑːrd/", "hotel", "A1"],
  ["pharmacy", "nhà thuốc", "noun", "/ˈfɑːrməsi/", "health", "A2"],
  ["desk lamp", "đèn bàn học", "noun", "/desk læmp/", "daily", "A1"],
  ["reusable bag", "túi tái sử dụng", "noun", "/riːˈjuːzəbl bæɡ/", "shopping", "B1"],
  ["espresso shot", "một suất cà phê đậm", "noun", "/eˈspresəʊ ʃɒt/", "cafe", "B1"],
  ["pedestrian zone", "phố đi bộ", "noun", "/pəˈdestriən zoʊn/", "travel", "B2"],
  ["nutrition label", "nhãn thành phần dinh dưỡng", "noun", "/njuˈtrɪʃən ˈleɪbl/", "food", "B2"],
  ["ticket kiosk", "máy bán vé tự động", "noun", "/ˈtɪkɪt ˈkiːɒsk/", "transport", "B1"],
  ["first-aid kit", "hộp sơ cứu", "noun", "/ˌfɜːrst ˈeɪd kɪt/", "health", "B1"],
];

const JA_SEEDS: readonly RawSeedTuple[] = [
  ["ラーメン", "mì ramen", "noun", "rāmen", "food", "A1"],
  ["抹茶ラテ", "trà xanh sữa", "noun", "matcha rate", "cafe", "A1"],
  ["切符", "vé tàu", "noun", "kippu", "transport", "A1"],
  ["改札口", "cổng soát vé", "noun", "kaisatsuguchi", "transport", "A2"],
  ["おにぎり", "cơm nắm", "noun", "onigiri", "food", "A1"],
  ["コンビニ", "cửa hàng tiện lợi", "noun", "konbini", "shopping", "A1"],
  ["領収書", "biên lai thanh toán", "noun", "ryōshūsho", "shopping", "B1"],
  ["薬局", "nhà thuốc", "noun", "yakkyoku", "health", "A2"],
  ["横断歩道", "vạch sang đường", "noun", "ōdanhodō", "transport", "B1"],
  ["メニュー", "thực đơn", "noun", "menyū", "cafe", "A1"],
  ["温泉", "suối nước nóng", "noun", "onsen", "travel", "A2"],
  ["フロント", "quầy lễ tân khách sạn", "noun", "furonto", "hotel", "A2"],
  ["傘立て", "giá để ô", "noun", "kasatate", "daily", "B1"],
  ["弁当", "hộp cơm trưa", "noun", "bentō", "food", "A1"],
  ["自動販売機", "máy bán hàng tự động", "noun", "jidōhanbaiki", "daily", "A2"],
  ["試着室", "phòng thử đồ", "noun", "shichakushitsu", "shopping", "B1"],
  ["手荷物", "hành lý xách tay", "noun", "tenimotsu", "travel", "B1"],
  ["非常口", "lối thoát hiểm", "noun", "hijōguchi", "travel", "A2"],
  ["焼き鳥", "thịt xiên nướng", "noun", "yakitori", "food", "A2"],
  ["処方箋", "đơn thuốc", "noun", "shohōsen", "health", "B2"],
];

const KO_SEEDS: readonly RawSeedTuple[] = [
  ["아이스 아메리카노", "cà phê Mỹ đá", "noun", "aiseu amerikano", "cafe", "A1"],
  ["김밥", "cơm cuộn rong biển", "noun", "gimbap", "food", "A1"],
  ["지하철역", "ga tàu điện ngầm", "noun", "jihacheolyeok", "transport", "A1"],
  ["영수증", "hóa đơn", "noun", "yeongsujeung", "shopping", "A2"],
  ["편의점", "cửa hàng tiện lợi", "noun", "pyeonuijeom", "shopping", "A1"],
  ["떡볶이", "bánh gạo cay", "noun", "tteokbokki", "food", "A1"],
  ["횡단보도", "vạch sang đường", "noun", "hoengdanbodo", "transport", "B1"],
  ["약국", "nhà thuốc", "noun", "yakguk", "health", "A1"],
  ["탑승권", "thẻ lên máy bay", "noun", "tapseunggwon", "travel", "B1"],
  ["객실 키", "thẻ phòng khách sạn", "noun", "gaeksil ki", "hotel", "A2"],
  ["텀블러", "bình giữ nhiệt", "noun", "teombeulleo", "daily", "A2"],
  ["메뉴판", "bảng thực đơn", "noun", "menyupan", "cafe", "A2"],
  ["계산대", "quầy thu ngân", "noun", "gyesandae", "shopping", "A2"],
  ["비빔밥", "cơm trộn Hàn Quốc", "noun", "bibimbap", "food", "A1"],
  ["환승 통로", "lối chuyển tuyến tàu", "noun", "hwanseung tongno", "transport", "B1"],
  ["면세점", "cửa hàng miễn thuế", "noun", "myeonsejeom", "travel", "B1"],
  ["우산꽂이", "giá để ô", "noun", "usankkoji", "daily", "B1"],
  ["비상구", "lối thoát hiểm", "noun", "bisanggu", "travel", "A2"],
  ["치킨", "gà rán", "noun", "chikin", "food", "A1"],
  ["처방전", "đơn thuốc", "noun", "cheobangjeon", "health", "B2"],
];

const ZH_SEEDS: readonly RawSeedTuple[] = [
  ["珍珠奶茶", "trà sữa trân châu", "noun", "zhēnzhū nǎichá", "cafe", "A1"],
  ["小笼包", "bánh bao tiểu long", "noun", "xiǎolóngbāo", "food", "A1"],
  ["地铁站", "ga tàu điện ngầm", "noun", "dìtiězhàn", "transport", "A1"],
  ["收据", "hóa đơn biên nhận", "noun", "shōujù", "shopping", "A2"],
  ["便利店", "cửa hàng tiện lợi", "noun", "biànlìdiàn", "shopping", "A1"],
  ["登机牌", "thẻ lên máy bay", "noun", "dēngjīpái", "travel", "A2"],
  ["斑马线", "vạch sang đường", "noun", "bānmǎxiàn", "transport", "B1"],
  ["药店", "hiệu thuốc", "noun", "yàodiàn", "health", "A1"],
  ["房卡", "thẻ từ phòng khách sạn", "noun", "fángkǎ", "hotel", "A2"],
  ["菜单", "thực đơn", "noun", "càidān", "cafe", "A1"],
  ["保温杯", "bình giữ nhiệt", "noun", "bǎowēnbēi", "daily", "A2"],
  ["收银台", "quầy thanh toán", "noun", "shōuyíntái", "shopping", "A2"],
  ["牛肉面", "mì thịt bò", "noun", "niúròumiàn", "food", "A1"],
  ["检票口", "cổng soát vé", "noun", "jiǎnpiàokǒu", "transport", "B1"],
  ["行李架", "giá để hành lý", "noun", "xínglǐjià", "travel", "B1"],
  ["安全出口", "lối thoát hiểm", "noun", "ānquán chūkǒu", "travel", "A2"],
  ["台灯", "đèn bàn", "noun", "táidēng", "daily", "A1"],
  ["试衣间", "phòng thử đồ", "noun", "shìyījiān", "shopping", "B1"],
  ["火锅", "lẩu", "noun", "huǒguō", "food", "A2"],
  ["急救箱", "hộp sơ cứu", "noun", "jíjiùxiāng", "health", "B2"],
];

const FR_SEEDS: readonly RawSeedTuple[] = [
  ["baguette", "bánh mì dài kiểu Pháp", "noun", "/ba.ɡɛt/", "food", "A1"],
  ["café crème", "cà phê kem sữa", "noun", "/ka.fe kʁɛm/", "cafe", "A1"],
  ["billet de métro", "vé tàu điện ngầm", "noun", "/bi.jɛ də me.tʁo/", "transport", "A1"],
  ["ticket de caisse", "hóa đơn tính tiền", "noun", "/ti.kɛ də kɛs/", "shopping", "A2"],
  ["boulangerie", "tiệm bánh mì", "noun", "/bu.lɑ̃ʒ.ʁi/", "food", "A1"],
  ["carte d'embarquement", "thẻ lên máy bay", "noun", "/kaʁt dɑ̃.baʁ.kə.mɑ̃/", "travel", "B1"],
  ["passage piéton", "vạch sang đường", "noun", "/pa.saʒ pje.tɔ̃/", "transport", "A2"],
  ["pharmacie", "nhà thuốc", "noun", "/faʁ.ma.si/", "health", "A1"],
  ["réception", "quầy lễ tân", "noun", "/ʁe.sɛp.sjɔ̃/", "hotel", "A1"],
  ["ardoise du jour", "bảng món đặc biệt trong ngày", "noun", "/aʁ.dwaz dy ʒuʁ/", "cafe", "B1"],
  ["gourde isotherme", "bình giữ nhiệt", "noun", "/ɡuʁd i.zɔ.tɛʁm/", "daily", "B1"],
  ["caisse", "quầy thu ngân", "noun", "/kɛs/", "shopping", "A2"],
  ["crêpe", "bánh kếp Pháp", "noun", "/kʁɛp/", "food", "A1"],
  ["quai", "sân ga", "noun", "/kɛ/", "transport", "A2"],
  ["consigne à bagages", "quầy gửi hành lý", "noun", "/kɔ̃.siɲ a ba.ɡaʒ/", "travel", "B2"],
  ["sortie de secours", "lối thoát hiểm", "noun", "/sɔʁ.ti də sə.kuʁ/", "travel", "A2"],
  ["lampe de bureau", "đèn bàn", "noun", "/lɑ̃p də by.ʁo/", "daily", "A2"],
  ["cabine d'essayage", "phòng thử đồ", "noun", "/ka.bin dɛ.sɛ.jaʒ/", "shopping", "B1"],
  ["pain au chocolat", "bánh sô-cô-la nướng", "noun", "/pɛ̃ o ʃɔ.kɔ.la/", "food", "A1"],
  ["ordonnance", "đơn thuốc bác sĩ", "noun", "/ɔʁ.dɔ.nɑ̃s/", "health", "B2"],
];

function buildLanguageSeeds(
  lang: TargetLanguageCode,
  langIndex: number,
  tuples: readonly RawSeedTuple[],
): readonly OfficialSeedSpec[] {
  return tuples.map(([term, sense, partOfSpeech, phonetic, topic, difficulty], idx) => {
    const seq = langIndex * 100 + idx + 1;
    const hex = seq.toString(16).padStart(12, "0");
    return {
      seedId: `00000000-0000-4000-8000-${hex}`,
      targetLanguage: lang,
      term,
      sense,
      partOfSpeech,
      phonetic,
      topic,
      difficulty,
      photoSlug: `seed-${lang}-${String(idx + 1).padStart(2, "0")}.webp`,
    };
  });
}

/**
 * Curated official cold-start seed catalog ("Từ Wordway" — EC-41, AC-08.4):
 * 20 moderated square-photo vocabulary Moments for each of the 5 v1.0 target languages (100 total).
 */
export const OFFICIAL_DISCOVER_SEEDS: readonly OfficialSeedSpec[] = [
  ...buildLanguageSeeds("en", 1, EN_SEEDS),
  ...buildLanguageSeeds("ja", 2, JA_SEEDS),
  ...buildLanguageSeeds("ko", 3, KO_SEEDS),
  ...buildLanguageSeeds("zh", 4, ZH_SEEDS),
  ...buildLanguageSeeds("fr", 5, FR_SEEDS),
];

export const OFFICIAL_SEED_SENDER_NAME = "Từ Wordway";
