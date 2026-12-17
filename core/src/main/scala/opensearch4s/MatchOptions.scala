package opensearch4s

enum Fuzziness(private[opensearch4s] val rendered: String):
  case Auto extends Fuzziness("AUTO")
  case Zero extends Fuzziness("0")
  case One  extends Fuzziness("1")
  case Two  extends Fuzziness("2")

enum MultiMatchType(private[opensearch4s] val rendered: String):
  case BestFields   extends MultiMatchType("best_fields")
  case MostFields   extends MultiMatchType("most_fields")
  case CrossFields  extends MultiMatchType("cross_fields")
  case Phrase       extends MultiMatchType("phrase")
  case PhrasePrefix extends MultiMatchType("phrase_prefix")
  case BoolPrefix   extends MultiMatchType("bool_prefix")

final class MatchOptions private (
    private[opensearch4s] val allTerms: Boolean,
    private[opensearch4s] val fuzziness: Option[Fuzziness],
    private[opensearch4s] val minimumShouldMatch: Option[String],
    private[opensearch4s] val analyzer: Option[String],
):
  def requireAllTerms: MatchOptions                       = copy(allTerms = true)
  def withFuzziness(value: Fuzziness): MatchOptions       = copy(fuzziness = Some(value))
  def withMinimumShouldMatch(value: String): MatchOptions = copy(minimumShouldMatch = Some(value))
  def withAnalyzer(name: String): MatchOptions            = copy(analyzer = Some(name))

  private def copy(
      allTerms: Boolean = allTerms,
      fuzziness: Option[Fuzziness] = fuzziness,
      minimumShouldMatch: Option[String] = minimumShouldMatch,
      analyzer: Option[String] = analyzer,
  ): MatchOptions = new MatchOptions(allTerms, fuzziness, minimumShouldMatch, analyzer)

object MatchOptions:
  val Default: MatchOptions = new MatchOptions(allTerms = false, fuzziness = None, minimumShouldMatch = None, analyzer = None)
