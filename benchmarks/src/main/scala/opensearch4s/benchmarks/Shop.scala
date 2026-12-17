package opensearch4s.benchmarks

import java.net.URI
import java.time.{Instant, LocalDate}
import java.util.concurrent.CompletableFuture
import java.nio.charset.StandardCharsets.UTF_8

import cats.Id
import io.circe.Codec
import com.sksamuel.elastic4s.{ElasticClient, ElasticRequest, HttpEntity, HttpClient as ElasticHttpClient, HttpResponse as ElasticHttpResponse}

import opensearch4s.testkit.Sync
import opensearch4s.circe.CirceCodec
import opensearch4s.json.{JsonBytes, JsonCodec}
import opensearch4s.http.{HttpBackend, HttpRequest, HttpResponse}
import opensearch4s.{ClientSettings, Fields, Index, OpenSearchClient, OpenSearchIndex}

import opensearch4s.testkit.Sync.{bridge, effect}

object Shop:
  final case class Maker(name: String, country: Option[String], founded: LocalDate) derives JsonCodec, Codec.AsObject

  final case class Product(
      id: String,
      title: String,
      description: Option[String],
      price: Double,
      stock: Int,
      inStock: Boolean,
      tags: List[String],
      maker: Maker,
      ratings: Vector[Int],
      releasedAt: Instant,
  ) derives JsonCodec, Codec.AsObject

  object Makers extends Fields[Maker]:
    val name = field.keyword(_.name)

  object Products extends Index[Product, String]("products", _.id):
    val title      = field.text(_.title)
    val price      = field.number(_.price)
    val stock      = field.number(_.stock)
    val inStock    = field.boolean(_.inStock)
    val tags       = field.keyword(_.tags)
    val maker      = field.obj(_.maker, Makers)
    val releasedAt = field.date(_.releasedAt)

  object CirceProducts extends Index[Product, String]("products", _.id)(using CirceCodec[Product](), summon)

  def product(number: Int): Product = Product(
    id = s"product-$number",
    title = s"Quiet mechanical keyboard, model $number",
    description = Option.when(number % 2 == 0)("A keyboard with “tactile” switches, for an office or a home"),
    price = 79.5 + number,
    stock = number   % 40,
    inStock = number % 40 > 0,
    tags = List("keyboard", "quiet", "office"),
    maker = Maker("ACME", Some("DE"), LocalDate.of(1990, 5, 1)),
    ratings = Vector(5, 4, 5, 3, 4),
    releasedAt = Instant.ofEpochSecond(1_760_000_000L + number * 60),
  )

  def searchAnswer(hits: Int): Array[Byte] =
    val rendered = (0 until hits).map { number =>
      s"""{"_index":"products","_id":"product-$number","_score":1.5,"_source":${JsonBytes.writeString(product(number))}}"""
    }

    s"""{"took":5,"timed_out":false,"_shards":{"total":1,"successful":1,"skipped":0,"failed":0},"hits":{"total":{"value":10000,"relation":"gte"},"max_score":1.5,"hits":${rendered
        .mkString("[", ",", "]")}}}""".getBytes(UTF_8)
  end searchAnswer

  def bulkAnswer(items: Int): Array[Byte] =
    val rendered = (0 until items).map { number =>
      s"""{"index":{"_index":"products","_id":"product-$number","_version":1,"result":"created","_shards":{"total":2,"successful":1,"failed":0},"_seq_no":$number,"_primary_term":1,"status":201}}"""
    }

    rendered.mkString("""{"took":30,"errors":false,"items":[""", ",", "]}").getBytes(UTF_8)
  end bulkAnswer

  val aggregationAnswer: Array[Byte] =
    val buckets = (0 until 50).map { number =>
      s"""{"key":"maker-$number","doc_count":${100 - number},"average":{"value":${number + 0.5}},"tags":{"doc_count_error_upper_bound":0,"sum_other_doc_count":0,"buckets":[{"key":"quiet","doc_count":7},{"key":"office","doc_count":3}]}}"""
    }

    s"""{"took":5,"timed_out":false,"_shards":{"total":1,"successful":1,"skipped":0,"failed":0},"hits":{"total":{"value":10000,"relation":"gte"},"max_score":null,"hits":[]},"aggregations":{"makers":{"doc_count_error_upper_bound":0,"sum_other_doc_count":12,"buckets":${buckets
        .mkString("[", ",", "]")}}}}""".getBytes(UTF_8)
  end aggregationAnswer

  def openSearch(answer: Array[Byte]): OpenSearchClient[Sync, Sync.Listed] =
    val backend = new HttpBackend:
      def send(node: URI, request: HttpRequest, headers: Vector[(String, String)]): CompletableFuture[HttpResponse] =
        CompletableFuture.completedFuture(HttpResponse(200, answer))

      def close(): Unit = ()

    OpenSearchClient.fromBackend[Sync, Sync.Listed](ClientSettings.of("http://localhost:9200"), backend)
  end openSearch

  def products(answer: Array[Byte]): OpenSearchIndex[Sync, Sync.Listed, Product, String] = openSearch(answer).index(Products)

  def elastic(answer: Array[Byte]): ElasticClient[Id] =
    ElasticClient[Id](
      new ElasticHttpClient[Id]:
        def send(request: ElasticRequest): Id[ElasticHttpResponse] =
          request.entity.foreach(entity => entity.get.getBytes(UTF_8))
          ElasticHttpResponse(200, Some(HttpEntity.StringEntity(new String(answer, UTF_8), Some("UTF-8"))), Map.empty)

        def close(): Id[Unit] = ()
    )
