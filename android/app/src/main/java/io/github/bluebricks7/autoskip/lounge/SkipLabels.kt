package io.github.bluebricks7.autoskip.lounge

import java.util.Locale

/**
 * What YouTube's Skip button says, by language. Only a fallback: the button is found by its
 * id first, which doesn't depend on the language. browser/skip.js has the same list.
 */
object SkipLabels {
  /** Language code (as Locale.getLanguage gives it) to labels, all lower case. */
  val BY_LANGUAGE: Map<String, List<String>> =
      mapOf(
          "en" to listOf("skip", "skip ad", "skip ads"),
          "es" to listOf("omitir", "omitir anuncio", "omitir anuncios", "saltar", "saltar anuncio", "saltar anuncios"),
          "pt" to listOf("pular", "pular anúncio", "pular anúncios", "ignorar", "ignorar anúncio", "ignorar anúncios"),
          "fr" to
              listOf(
                  "ignorer", "ignorer l'annonce", "ignorer les annonces", "passer", "passer l'annonce",
                  "passer les annonces"),
          "de" to listOf("überspringen", "werbung überspringen", "anzeige überspringen", "anzeigen überspringen"),
          "it" to listOf("salta", "salta annuncio", "salta annunci", "ignora annuncio", "ignora annunci"),
          "nl" to listOf("overslaan", "advertentie overslaan", "advertenties overslaan"),
          "tr" to listOf("atla", "reklamı atla", "reklamları atla"),
          "id" to listOf("lewati", "lewati iklan"),
          "pl" to listOf("pomiń", "pomiń reklamę", "pomiń reklamy"),
          "ru" to listOf("пропустить", "пропустить рекламу"),
          "uk" to listOf("пропустити", "пропустити рекламу"),
          "ar" to listOf("تخطي", "تخطي الإعلان", "تخطي الإعلانات"),
          "hi" to listOf("स्किप करें", "विज्ञापन स्किप करें", "छोड़ें", "विज्ञापन छोड़ें"),
          "ur" to listOf("اسکپ کریں", "اشتہار اسکپ کریں", "نظر انداز کریں"),
          "bn" to listOf("এড়িয়ে যান", "বিজ্ঞাপন এড়িয়ে যান"),
          "ja" to listOf("スキップ", "広告をスキップ"),
          "ko" to listOf("건너뛰기", "광고 건너뛰기"),
          "zh" to listOf("跳过", "跳过广告", "略過", "略過廣告"),
          "vi" to listOf("bỏ qua", "bỏ qua quảng cáo"),
          "th" to listOf("ข้าม", "ข้ามโฆษณา"),
      )

  private val ALL: Set<String> = BY_LANGUAGE.values.flatten().toSet()

  /** Lower case, without arrows and other symbols around the words, single spaces, ’ as '. */
  fun normalize(text: CharSequence): String =
      text.toString()
          .replace('’', '\'')
          .replace(Regex("""[^\p{L}\p{M}' ]"""), " ")
          .replace(Regex("""\s+"""), " ")
          .trim()
          .lowercase(Locale.ROOT)

  /** Whether a button's text is exactly what a Skip button says, in any language. */
  fun isSkipLabel(text: CharSequence?): Boolean = text != null && normalize(text) in ALL

  /**
   * Words to search the screen for, for the phone's language and English. Only the shortest
   * ones: a search finds any text that contains them.
   */
  fun searchWords(language: String): List<String> {
    val lang = if (language == "in") "id" else language // older Java name for Indonesian
    val labels = (BY_LANGUAGE[lang].orEmpty() + BY_LANGUAGE.getValue("en")).distinct()
    return labels.filter { label -> labels.none { it != label && label.contains(it) } }
  }
}
