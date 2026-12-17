package opensearch4s

enum SortMode(private[opensearch4s] val rendered: String):
  case Min    extends SortMode("min")
  case Max    extends SortMode("max")
  case Avg    extends SortMode("avg")
  case Sum    extends SortMode("sum")
  case Median extends SortMode("median")

enum Sort[E]:
  private[opensearch4s] case Field(path: String, descending: Boolean, missingFirst: Boolean, mode: Option[SortMode], needsConstantFirst: Boolean)
  private[opensearch4s] case Score()
  private[opensearch4s] case IndexOrder()
  private[opensearch4s] case Distance(path: String, from: GeoPoint, descending: Boolean)
  private[opensearch4s] case Nested[A, B](at: String, by: Sort[B], mode: SortMode) extends Sort[A]

  private[opensearch4s] def isBrokenAsFirst: Boolean =
    this match
      case field: Field[E] => field.needsConstantFirst
      case _: Nested[?, ?] => true
      case _               => false

  def withMissingFirst: Sort[E] =
    this match
      case field: Field[E]      => field.copy(missingFirst = true)
      case Nested(at, by, mode) => Nested(at, by.withMissingFirst, mode)
      case other                => other

  def withMode(value: SortMode): Sort[E] =
    this match
      case field: Field[E]   => field.copy(mode = Some(value))
      case Nested(at, by, _) => Nested(at, by, value)
      case other             => other

object Sort:
  def byScore[E]: Sort[E]      = Score()
  def byIndexOrder[E]: Sort[E] = IndexOrder()
