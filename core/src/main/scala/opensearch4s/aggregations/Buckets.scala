package opensearch4s.aggregations

final case class Bucket[K, S] private[opensearch4s] (key: K, count: Long, aggs: S)

final case class Buckets[K, S] private[opensearch4s] (buckets: List[Bucket[K, S]], otherCount: Long):
  def keys: List[K] = buckets.map(_.key)

  def counts: List[(K, Long)] = buckets.map(bucket => (bucket.key, bucket.count))

  def get(key: K): Option[Bucket[K, S]] = buckets.find(_.key == key)

final case class Group[S] private[opensearch4s] (count: Long, aggs: S)

final case class Stats private[opensearch4s] (count: Long, min: Option[Double], max: Option[Double], avg: Option[Double], sum: Double)

final case class Percentiles private[opensearch4s] (values: List[(Double, Option[Double])]):
  def apply(percent: Double): Option[Double] = values.collectFirst { case (`percent`, value) => value }.flatten
