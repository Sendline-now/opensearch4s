package opensearch4s.fields

import java.time.{Instant, ZoneId, ZoneOffset}

import scala.compiletime.error
import scala.annotation.{targetName, unused}

import opensearch4s.aggregations.*
import opensearch4s.internal.Encoded
import opensearch4s.json.{JsonCodec, RawJson}
import opensearch4s.{GeoPoint, MatchOptions, NestedScore, Query, Sort, SortMode}

sealed trait Field[E, V]:
  type At[X] <: Field[X, V]

  def path: String

  private[opensearch4s] def under[X](prefix: String): At[X]

  def isPresent: Query[E] = Query.Exists(path)
  def isMissing: Query[E] = !isPresent

  override def toString: String = path

sealed trait SearchedField[E]:
  def path: String

  private[opensearch4s] def weight: Double = 1.0

  def boosted(boost: Double): SearchedField[E] = BoostedField(path, boost)

private final class BoostedField[E](val path: String, boost: Double) extends SearchedField[E]:
  private[opensearch4s] override def weight: Double = boost

sealed trait TermField[E, V] extends Field[E, V]:
  private[opensearch4s] def codec: JsonCodec[V]

  private[opensearch4s] def operandCodec: JsonCodec[V] = codec

  def equalTo(value: V): Query[E] = Query.Term(path, Encoded(value)(using operandCodec))

  @targetName("equalToValue")
  def ===(value: V): Query[E] = equalTo(value)

  @targetName("notEqualToValue")
  def =!=(value: V): Query[E] = !equalTo(value)

  def in(values: Iterable[V]): Query[E] =
    if values.isEmpty
    then Query.MatchNone()
    else Query.Terms(path, values.iterator.map(Encoded(_)(using operandCodec)).toVector)

  def in(first: V, rest: V*): Query[E] = in(first +: rest)

  def notIn(values: Iterable[V]): Query[E] = !in(values)

  def notIn(first: V, rest: V*): Query[E] = !in(first +: rest)

  def asc: Sort[E]  = sorted(descending = false)
  def desc: Sort[E] = sorted(descending = true)

  private def sorted(descending: Boolean): Sort[E] =
    Sort.Field(path, descending, missingFirst = false, mode = None, needsConstantFirst = isSortedWrongly)

  private[opensearch4s] def isSortedWrongly: Boolean = false

  def cardinality: Agg[E, Long] = MetricAgg.count("cardinality", path)
  def valueCount: Agg[E, Long]  = MetricAgg.count("value_count", path)

  def terms: BucketsAgg[E, V, NoAggs] = terms()

  def terms(size: Int = 10, order: BucketOrder = BucketOrder.CountDescending, minDocCount: Int = 1): BucketsAgg[E, V, NoAggs] =
    BucketsAgg.terms(path, size, order, minDocCount, bucketKey)

  private[opensearch4s] def bucketKey: BucketKey[V] = codec.decode

sealed trait OrderedField[E, V] extends TermField[E, V]:
  def gt(value: V): Query[E]  = range(Bounds(gt = Some(value)))
  def gte(value: V): Query[E] = range(Bounds(gte = Some(value)))
  def lt(value: V): Query[E]  = range(Bounds(lt = Some(value)))
  def lte(value: V): Query[E] = range(Bounds(lte = Some(value)))

  def between(from: V, to: V): Query[E] = range(Bounds(gte = Some(from), lte = Some(to)))

  def range(bounds: Bounds[V]): Query[E] = Query.Range(path, bounds.map(Encoded(_)(using operandCodec)))

final class TextField[E] private[opensearch4s] (val path: String) extends Field[E, String], SearchedField[E]:
  type At[X] = TextField[X]

  private[opensearch4s] def under[X](prefix: String): TextField[X] = TextField(prefix + path)

  @targetName("equalToValue")
  inline def ===(value: String): Query[E] =
    error("a text field is searched, not compared: use matches, or declare field.variant(title, \"raw\").keyword and compare that")

  inline def asc: Sort[E]  = error("a text field has no order: declare field.variant(title, \"raw\").keyword and sort by that")
  inline def desc: Sort[E] = error("a text field has no order: declare field.variant(title, \"raw\").keyword and sort by that")

  inline def terms: BucketsAgg[E, String, NoAggs] = error("a text field is not grouped by: declare field.variant(title, \"raw\").keyword and group by that")

  def matches(text: String, configure: MatchOptions => MatchOptions = identity): Query[E] = Query.Match(path, text, configure(MatchOptions.Default))

  def matchesPhrase(text: String, slop: Int = 0): Query[E] = Query.MatchPhrase(path, text, slop)

  def matchesPhrasePrefix(text: String, maxExpansions: Int = 50): Query[E] = Query.MatchPhrasePrefix(path, text, maxExpansions)

final class KeywordField[E, V] private[opensearch4s] (val path: String)(using private[opensearch4s] val codec: JsonCodec[V]) extends TermField[E, V], SearchedField[E]:
  type At[X] = KeywordField[X, V]

  private[opensearch4s] def under[X](prefix: String): KeywordField[X, V] = KeywordField(prefix + path)

  private[opensearch4s] override def bucketKey: BucketKey[V] = KeywordKey.reading(codec)

  def startsWith(text: String, caseInsensitive: Boolean = false): Query[E] = Query.Prefix(path, text, caseInsensitive)

  def contains(text: String, caseInsensitive: Boolean = false): Query[E] = wildcard(s"*${Query.escapeWildcards(text)}*", caseInsensitive)

  def wildcard(pattern: String, caseInsensitive: Boolean = false): Query[E] = Query.Wildcard(path, pattern, caseInsensitive)

  def regexp(pattern: String): Query[E] = Query.Regexp(path, pattern)

sealed trait NumericField[E, V] extends OrderedField[E, V]:
  type At[X] <: NumericField[X, V]

  def avg: Agg[E, Option[Double]] = MetricAgg.value("avg", path)
  def min: Agg[E, Option[Double]] = MetricAgg.value("min", path)
  def max: Agg[E, Option[Double]] = MetricAgg.value("max", path)
  def sum: Agg[E, Double]         = MetricAgg.total("sum", path)
  def stats: Agg[E, Stats]        = MetricAgg.stats(path)

  def percentiles(first: Double, rest: Double*): Agg[E, Percentiles] = MetricAgg.percentiles(path, first +: rest.toVector)

  def histogram(interval: Double, minDocCount: Int = 0): BucketsAgg[E, Double, NoAggs] = BucketsAgg.histogram(path, interval, minDocCount)

  def ranges(first: (String, Bounds[V]), rest: (String, Bounds[V])*): BucketsAgg[E, String, NoAggs] =
    BucketsAgg.ranges("range", path, (first +: rest).map((name, bounds) => (name, bounds.map(Encoded(_)(using operandCodec)))).toVector)

final class NumberField[E, V] private[opensearch4s] (val path: String)(using private[opensearch4s] val codec: JsonCodec[V]) extends NumericField[E, V]:
  type At[X] = NumberField[X, V]

  private[opensearch4s] def under[X](prefix: String): NumberField[X, V] = NumberField(prefix + path)

final class ScaledFloatField[E, V] private[opensearch4s] (val path: String, scalingFactor: Double)(using private[opensearch4s] val codec: JsonCodec[V])
    extends NumericField[E, V]:
  type At[X] = ScaledFloatField[X, V]

  private[opensearch4s] def under[X](prefix: String): ScaledFloatField[X, V] = ScaledFloatField(prefix + path, scalingFactor)

  private[opensearch4s] override def bucketKey: BucketKey[V] = in => RawJson.of(math.round(in.readDouble() * scalingFactor) / scalingFactor).as[V]

  private[opensearch4s] override def isSortedWrongly: Boolean = true

final class DateField[E, V] private[opensearch4s] (val path: String, private[opensearch4s] override val isSortedWrongly: Boolean)(using
    private[opensearch4s] val codec: JsonCodec[V],
    dates: DateType[V]
) extends OrderedField[E, V]:
  type At[X] = DateField[X, V]

  private[opensearch4s] def under[X](prefix: String): DateField[X, V] = DateField(prefix + path, isSortedWrongly)

  private[opensearch4s] override val operandCodec: JsonCodec[V] = DateOperand.precise(codec)

  private[opensearch4s] override def bucketKey: BucketKey[V] = in => dates.fromInstant(Instant.ofEpochMilli(in.readLong()), ZoneOffset.UTC)

  def min: Agg[E, Option[V]] = MetricAgg.date("min", path, dates)
  def max: Agg[E, Option[V]] = MetricAgg.date("max", path, dates)

  def histogram(interval: DateInterval, zone: ZoneId = ZoneOffset.UTC, minDocCount: Int = 0): BucketsAgg[E, V, NoAggs] =
    BucketsAgg.dateHistogram(path, interval, zone, minDocCount, dates)

  def ranges(first: (String, Bounds[V]), rest: (String, Bounds[V])*): BucketsAgg[E, String, NoAggs] =
    BucketsAgg.ranges("date_range", path, (first +: rest).map((name, bounds) => (name, bounds.map(Encoded(_)(using operandCodec)))).toVector)

final class BooleanField[E, V] private[opensearch4s] (val path: String, wrap: Boolean => V)(using private[opensearch4s] val codec: JsonCodec[V]) extends TermField[E, V]:
  type At[X] = BooleanField[X, V]

  private[opensearch4s] def under[X](prefix: String): BooleanField[X, V] = BooleanField(prefix + path, wrap)

  private[opensearch4s] override def bucketKey: BucketKey[V] = in => wrap(in.readInt() == 1)

  def isTrue: Query[E]  = equalTo(wrap(true))
  def isFalse: Query[E] = equalTo(wrap(false))

final class IpField[E, V] private[opensearch4s] (val path: String)(using private[opensearch4s] val codec: JsonCodec[V]) extends OrderedField[E, V]:
  type At[X] = IpField[X, V]

  private[opensearch4s] def under[X](prefix: String): IpField[X, V] = IpField(prefix + path)

  def within(cidr: String): Query[E] = Query.Term(path, Encoded(cidr))

final class GeoPointField[E] private[opensearch4s] (val path: String) extends Field[E, GeoPoint]:
  type At[X] = GeoPointField[X]

  private[opensearch4s] def under[X](prefix: String): GeoPointField[X] = GeoPointField(prefix + path)

  def within(distance: Distance, of: GeoPoint): Query[E] = Query.GeoDistance(path, of, distance)

  def withinBox(topLeft: GeoPoint, bottomRight: GeoPoint): Query[E] = Query.GeoBoundingBox(path, topLeft, bottomRight)

  def nearestTo(point: GeoPoint): Sort[E] = Sort.Distance(path, point, descending = false)

final class VectorField[E] private[opensearch4s] (val path: String, val dimension: Int) extends Field[E, Array[Float]]:
  type At[X] = VectorField[X]

  private[opensearch4s] def under[X](prefix: String): VectorField[X] = VectorField(prefix + path, dimension)

  def nearest(vector: Array[Float], k: Int): Query[E] = search(vector, k, None)

  def nearest(vector: Array[Float], k: Int, filter: Query[E]): Query[E] = search(vector, k, Some(filter))

  private def search(vector: Array[Float], k: Int, filter: Option[Query[E]]): Query[E] =
    require(vector.length == dimension, s"$path holds vectors of $dimension numbers, not of ${vector.length}")
    Query.Nearest(path, vector.toVector, k, filter)

final class ObjectField[E, B] private[opensearch4s] (val path: String) extends Field[E, B]:
  type At[X] = ObjectField[X, B]

  private[opensearch4s] def under[X](prefix: String): ObjectField[X, B] = ObjectField(prefix + path)

  @targetName("inner")
  def /[V](field: Field[B, V]): field.At[E] = field.under[E](s"$path.")

  def where(query: Query[B]): Query[E] = Query.Within(path, query)

final class NestedField[E, B] private[opensearch4s] (val path: String) extends Field[E, B]:
  type At[X] = NestedField[X, B]

  private[opensearch4s] def under[X](prefix: String): NestedField[X, B] = NestedField(prefix + path)

  override def isPresent: Query[E] = exists(Query.MatchAll())

  def exists(query: Query[B], score: NestedScore = NestedScore.Avg): Query[E] = Query.Nested(path, query, score)

  def sort(by: Sort[B], mode: SortMode): Sort[E] = Sort.Nested(path, by, mode)

  inline def aggregate[N <: Tuple, V <: Tuple](aggs: NamedTuple.NamedTuple[N, V])(using
      Tuple.Union[V] <:< Agg[B, ?]
  ): Agg[E, Group[NamedTuple.NamedTuple[N, Results[V]]]] =
    GroupAgg.nested(path, SubAggs.of[B, N, V](aggs))

final class RawField[E, V] private[opensearch4s] (val path: String) extends Field[E, V]:
  type At[X] = RawField[X, V]

  private[opensearch4s] def under[X](prefix: String): RawField[X, V] = RawField(prefix + path)

  def keyword(name: String): KeywordField[E, String] = KeywordField(s"$path.$name")

  def text(name: String): TextField[E] = TextField(s"$path.$name")

  def number[N: JsonCodec](name: String)(using @unused numeric: NumericType[N]): NumberField[E, N] = NumberField(s"$path.$name")
