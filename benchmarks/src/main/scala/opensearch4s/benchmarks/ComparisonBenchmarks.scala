package opensearch4s.benchmarks

import java.util.concurrent.TimeUnit

import cats.Id
import org.openjdk.jmh.annotations.*
import com.sksamuel.elastic4s.ElasticDsl
import com.sksamuel.elastic4s.ElasticClient
import com.sksamuel.elastic4s.circe.{hitReaderWithCirce, indexableWithCirce}

import opensearch4s.testkit.Sync
import opensearch4s.OpenSearchIndex
import opensearch4s.benchmarks.Shop.{CirceProducts, Makers, Product, Products}

@State(Scope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class SearchBenchmark:
  @Param(Array("10", "1000"))
  var hits: Int = 10

  private var ours: OpenSearchIndex[Sync, Sync.Listed, Product, String]      = null
  private var oursCirce: OpenSearchIndex[Sync, Sync.Listed, Product, String] = null
  private var elastic: ElasticClient[Id]                                     = null

  @Setup
  def prepare(): Unit =
    val answer = Shop.searchAnswer(hits)
    ours = Shop.products(answer)
    oursCirce = Shop.openSearch(answer).index(CirceProducts)
    elastic = Shop.elastic(answer)

    val expected = List.tabulate(hits)(Shop.product)
    require(opensearch4s() == expected && opensearch4sWithCirce() == expected && elastic4s().toList == expected, "the clients disagree on the documents")

  @Benchmark
  def opensearch4s(): List[Product] = ours.search(Products.title.matches("keyboard")).limit(hits).documents.unsafeRun()

  @Benchmark
  def opensearch4sWithCirce(): List[Product] = oursCirce.search(Products.title.matches("keyboard")).limit(hits).documents.unsafeRun()

  @Benchmark
  def elastic4s(): IndexedSeq[Product] =
    import ElasticDsl.*
    elastic.execute(search("products").query(matchQuery("title", "keyboard")).limit(hits)).result.to[Product]

@State(Scope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class BulkBenchmark:
  private val documents = List.tabulate(500)(Shop.product)
  private val answer    = Shop.bulkAnswer(500)
  private val ours      = Shop.products(answer)
  private val oursCirce = Shop.openSearch(answer).index(CirceProducts)
  private val elastic   = Shop.elastic(answer)

  @Benchmark
  def opensearch4s(): Int = ours.saveAll(documents).unsafeRun().created

  @Benchmark
  def opensearch4sWithCirce(): Int = oursCirce.saveAll(documents).unsafeRun().created

  @Benchmark
  def elastic4s(): Int =
    import ElasticDsl.*
    elastic.execute(bulk(documents.map(document => indexInto("products").id(document.id).doc(document)))).result.successes.size

@State(Scope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class AggregationBenchmark:
  private val ours    = Shop.products(Shop.aggregationAnswer)
  private val elastic = Shop.elastic(Shop.aggregationAnswer)

  @Benchmark
  def opensearch4s(): Double =
    val found = ours.search
      .aggregate((makers = (Products.maker / Makers.name).terms(size = 50).aggregate((average = Products.price.avg, tags = Products.tags.terms))))
      .aggregations
      .unsafeRun()

    found.makers.buckets.map(bucket => bucket.count + bucket.aggs.average.getOrElse(0.0) + bucket.aggs.tags.buckets.map(_.count).sum).sum
  end opensearch4s

  @Benchmark
  def elastic4s(): Double =
    import ElasticDsl.*
    import com.sksamuel.elastic4s.requests.searches.aggs.responses.bucket.Terms

    val request = search("products")
      .size(0)
      .aggs(termsAgg("makers", "maker.name").size(50).subAggregations(avgAgg("average", "price"), termsAgg("tags", "tags")))

    elastic
      .execute(request)
      .result
      .aggregations
      .result[Terms]("makers")
      .buckets
      .map(bucket => bucket.docCount + bucket.avg("average").valueOpt.getOrElse(0.0) + bucket.result[Terms]("tags").buckets.map(_.docCount).sum)
      .sum
  end elastic4s

@State(Scope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class RenderBenchmark:
  private val ours = Shop.products(Array.emptyByteArray)

  @Benchmark
  def opensearch4s(): String =
    ours
      .search(Products.title.matches("quiet keyboard"))
      .filter(Products.inStock.isTrue && Products.price.lt(200.0) && Products.tags.in("quiet", "office") && (Products.maker / Makers.name) =!= "Bolt")
      .sort(Products.releasedAt.desc)
      .limit(20)
      .body
      .text

  @Benchmark
  def elastic4s(): String =
    import ElasticDsl.*

    val request = search("products")
      .query(
        boolQuery()
          .must(matchQuery("title", "quiet keyboard"))
          .filter(
            boolQuery()
              .must(termQuery("inStock", true), rangeQuery("price").lt(200.0), termsQuery("tags", "quiet", "office"))
              .not(termQuery("maker.name", "Bolt"))
          )
      )
      .sortBy(fieldSort("releasedAt").desc())
      .limit(20)

    SearchHandler.build(request).entity.map(_.get).getOrElse("")
  end elastic4s
