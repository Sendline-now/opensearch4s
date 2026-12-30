package opensearch4s.benchmarks

import java.nio.file.{Files, Path}

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

// format: off
object ComingFromElastic4sSideBySideSpec:

  object Before:
    import io.circe.Codec

    final case class Product(
        id: String,
        title: String,
        brand: String,
        price: Double,
        stock: Int,
    ) derives Codec.AsObject

    import scala.concurrent.Future
    import scala.concurrent.duration.*
    import scala.concurrent.ExecutionContext.Implicits.global

    import com.sksamuel.elastic4s.*
    import com.sksamuel.elastic4s.ElasticDsl.*
    import com.sksamuel.elastic4s.http.JavaClient
    import com.sksamuel.elastic4s.circe.{hitReaderWithCirce, indexableWithCirce}
    import com.sksamuel.elastic4s.requests.common.RefreshPolicy
    import com.sksamuel.elastic4s.requests.script.Script
    import com.sksamuel.elastic4s.requests.searches.SearchIterator
    import com.sksamuel.elastic4s.requests.searches.aggs.responses.bucket.Terms

    def connect(uri: String): ElasticClient[Future] =
      ElasticClient(
        JavaClient(ElasticProperties(uri))
      )

    def create(client: ElasticClient[Future]) =
      client.execute(
        createIndex("products").mapping(
          properties(
            keywordField("id"),
            textField("title").analyzer("english"),
            keywordField("brand"),
            doubleField("price"),
            intField("stock")
          )
        )
      )

    def save(client: ElasticClient[Future], product: Product) =
      client.execute(
        indexInto("products")
          .id(product.id)
          .doc(product)
          .refresh(RefreshPolicy.WaitFor)
      )

    def read(client: ElasticClient[Future]): Future[Option[Product]] =
      client.execute(get("products", "1")).map {
        case RequestSuccess(_, _, _, found) =>
          found.toOpt[Product]
        case failed: RequestFailure =>
          throw failed.error.asException
      }

    def find(client: ElasticClient[Future]): Future[Seq[Product]] =
      client
        .execute(
          search("products")
            .query(
              boolQuery()
                .must(matchQuery("title", "quiet keyboard"))
                .filter(
                  termQuery("brand", "ACME"),
                  rangeQuery("price").lt(100)
                )
            )
            .sortByFieldAsc("price")
            .limit(20)
        )
        .map(_.result.to[Product])

    def aggregate(client: ElasticClient[Future]): Future[Seq[(String, Double)]] =
      client
        .execute(
          search("products").size(0).aggs(
            termsAgg("brands", "brand")
              .subAggregations(avgAgg("price", "price"))
          )
        )
        .map { response =>
          response.result.aggregations
            .result[Terms]("brands")
            .buckets
            .map(b => b.key -> b.avg("price").value)
        }

    def update(client: ElasticClient[Future]) =
      client.execute(
        updateById("products", "1")
          .script(
            Script("ctx._source.price = params.price;" +
              "ctx._source.stock -= params.sold")
              .param("price", 69.0)
              .param("sold", 1)
          )
          .retryOnConflict(3)
      )

    def saveAll(client: ElasticClient[Future], products: List[Product]) =
      client
        .execute(
          bulk(
            products.map { product =>
              indexInto("products")
                .id(product.id)
                .doc(product)
            }
          )
        )
        .map { response =>
          val failures = response.result.failures
          if failures.nonEmpty
          then sys.error(s"${failures.size} failed")
        }

    def all(client: ElasticClient[Future]): Iterator[Product] =
      given Duration = 30.seconds

      SearchIterator.iterate[Product](
        client,
        search("products").keepAlive("1m").size(500)
      )

    def shown(client: ElasticClient[Future]): String =
      client.show(
        search("products").termQuery("brand", "ACME")
      )
  end Before

  object After:
    import opensearch4s.Index
    import opensearch4s.json.JsonCodec

    final case class Product(
        id: String,
        title: String,
        brand: String,
        price: Double,
        stock: Int,
    ) derives JsonCodec

    object Products
        extends Index[Product, String]("products", _.id):
      val id    = field.keyword(_.id)
      val title = field.text(_.title, _.analyzer("english"))
      val brand = field.keyword(_.brand)
      val price = field.number(_.price)
      val stock = field.number(_.stock)

    import cats.effect.{IO, Resource}

    import opensearch4s.runtime.cats.CatsInstances.given
    import opensearch4s.{ClientSettings, OpenSearchClient, OpenSearchIndex, Refresh, Update}
    import opensearch4s.runtime.cats.{CatsStream, OpenSearchClientResource}

    type Table = OpenSearchIndex[IO, CatsStream[IO], Product, String]

    def connect(uri: String): Resource[IO, OpenSearchClient[IO, CatsStream[IO]]] =
      OpenSearchClientResource[IO](
        ClientSettings.of(uri)
      )

    def table(client: OpenSearchClient[IO, CatsStream[IO]]): Table =
      val products = client.index(Products)

      products

    def create(products: Table) =
      products.create

    def save(products: Table, product: Product) =
      products
        .withRefresh(Refresh.WaitFor)
        .save(product)

    def read(products: Table): IO[Option[Product]] =
      products.get("1")

    def find(products: Table): IO[List[Product]] =
      products
        .search(Products.title.matches("quiet keyboard"))
        .filter(
          Products.brand === "ACME" &&
            Products.price.lt(100)
        )
        .sort(Products.price.asc)
        .limit(20)
        .documents

    def aggregate(products: Table): IO[List[(String, Option[Double])]] =
      products.search
        .aggregate(
          (brands = Products.brand.terms
            .aggregate((price = Products.price.avg)))
        )
        .aggregations
        .map { found =>
          found.brands.buckets
            .map(b => b.key -> b.aggs.price)
        }

    def update(products: Table) =
      products.update(
        "1",
        Update.of[Product]
          .set(_.price, 69.0)
          .increment(_.stock, -1),
      )

    def saveAll(products: Table, list: List[Product]) =
      products.saveAll(list)

    def all(products: Table): fs2.Stream[IO, Product] =
      products.search.batchSize(500).stream

    def shown(products: Table): String =
      products
        .search(Products.brand === "ACME")
        .body
        .text
  end After

  object Together:
    import scala.concurrent.ExecutionContext.Implicits.global

    import cats.syntax.all.*
    import cats.effect.{IO, Resource}
    import com.sksamuel.elastic4s.http.JavaClient
    import com.sksamuel.elastic4s.{ElasticClient, ElasticProperties}

    import opensearch4s.ClientSettings
    import opensearch4s.runtime.cats.OpenSearchClientResource

    def clients(uri: String) =
      val elastic = Resource.make(
        IO(ElasticClient(JavaClient(ElasticProperties(uri))))
      )(client => IO.fromFuture(IO(client.close())))

      (elastic, OpenSearchClientResource[IO](ClientSettings.of(uri))).tupled
  end Together
  // format: on

  private val spec  = Path.of("benchmarks", "src", "test", "scala", "opensearch4s", "benchmarks", "ComingFromElastic4sSideBySideSpec.scala")
  private val guide = Path.of("docs", "coming-from-elastic4s.md")

  private def lines(text: String): List[String] = text.linesIterator.map(_.trim).filter(_.nonEmpty).toList

  private def program(name: String): List[String] =
    lines(Files.readString(spec)).dropWhile(_ != s"object $name:").takeWhile(_ != s"end $name")

  private def examples(library: String): List[String] =
    raw"(?s)```scala $library\r?\n(.*?)```".r.findAllMatchIn(Files.readString(guide)).map(_.group(1)).toList

  private def missing(library: String, name: String): List[String] =
    examples(library).flatMap(_.split(raw"\r?\n\r?\n")).filterNot(part => program(name).containsSlice(lines(part)))

end ComingFromElastic4sSideBySideSpec

final class ComingFromElastic4sSideBySideSpec extends AnyWordSpec, Matchers:
  import ComingFromElastic4sSideBySideSpec.{examples, missing}

  "the guide's examples" should {

    "come in pairs" in {
      examples("elastic4s") should not be empty
      examples("elastic4s") should have size examples("opensearch4s").size
      examples("together") should have size 1
    }

    "be the elastic4s code compiled here" in {
      missing("elastic4s", "Before") shouldBe empty
    }

    "be the opensearch4s code compiled here" in {
      missing("opensearch4s", "After") shouldBe empty
    }

    "be the code compiled here where both clients are used" in {
      missing("together", "Together") shouldBe empty
    }
  }
