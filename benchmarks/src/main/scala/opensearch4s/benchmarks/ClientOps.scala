package opensearch4s.benchmarks

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

import cats.effect.IO
import rapid.Task as RapidTask
import zio.{Runtime, Task, Unsafe}
import com.sksamuel.elastic4s.http.JavaClient
import kyo.{AllowUnsafe, Duration as KyoDuration, KyoApp, Sync as KyoSync}
import com.sksamuel.elastic4s.circe.{hitReaderWithCirce, indexableWithCirce}
import com.sksamuel.elastic4s.{ElasticClient, ElasticDsl, ElasticProperties, Response}
import com.sksamuel.elastic4s.requests.searches.aggs.responses.bucket.Terms

import opensearch4s.runtime.zio.ZioStream
import opensearch4s.runtime.cats.CatsStream
import opensearch4s.runtime.rapid.RapidStream
import opensearch4s.runtime.kyo.{KIO, KStream}
import opensearch4s.benchmarks.Shop.{Product, Products}
import opensearch4s.benchmarks.sdk.{JavaProduct, JavaShop}
import opensearch4s.{ClientSettings, Effect, OpenSearchClient, StreamBridge, Update}

import scala.concurrent.duration.given
import scala.concurrent.{Await, Future}
import scala.jdk.CollectionConverters.given
import cats.effect.unsafe.implicits.given
import scala.concurrent.ExecutionContext.Implicits.given
import opensearch4s.runtime.zio.ZioInstances.given
import opensearch4s.runtime.kyo.KyoInstances.given
import opensearch4s.runtime.cats.CatsInstances.given
import opensearch4s.runtime.rapid.RapidInstances.given

trait ClientOps:
  def get(id: String): Any
  def search(limit: Int): Seq[Any]
  def averages(): Double
  def save(number: Int): Any
  def saveHundred(): Int
  def update(id: String, price: Double): Any
  def products: Seq[Any]
  def close(): Unit

object ClientOps:
  val Documents = 10000

  private val Host = "127.0.0.1"
  private val Port = 9200
  private val Root = s"http://$Host:$Port"

  private val batch     = List.tabulate(100)(Shop.product)
  private val javaBatch = batch.map(Shop.toJava).asJava

  private given AllowUnsafe = AllowUnsafe.embrace.danger

  private type Run[F[*]] = [A] => F[A] => A

  private val runCats: Run[IO]         = [A] => (io: IO[A]) => io.unsafeRunSync()
  private val runZio: Run[Task]        = [A] => (task: Task[A]) => Unsafe.unsafe(u ?=> Runtime.default.unsafe.run(task).getOrThrow())
  private val runRapid: Run[RapidTask] = [A] => (task: RapidTask[A]) => task.sync()
  private val runKyo: Run[KIO]         = [A] => (io: KIO[A]) => KyoSync.Unsafe.evalOrThrow(KyoApp.runAndBlock(KyoDuration.fromScala(30.seconds))(io))

  def named(stack: String): ClientOps =
    stack match
      case "opensearch-java"    => Java()
      case "elastic4s"          => Elastic()
      case "opensearch4s-cats"  => opensearch4s[IO, CatsStream[IO]](runCats)
      case "opensearch4s-zio"   => opensearch4s[Task, ZioStream](runZio)
      case "opensearch4s-rapid" => opensearch4s[RapidTask, RapidStream](runRapid)
      case "opensearch4s-kyo"   => opensearch4s[KIO, KStream](runKyo)

  def seed(): Unit =
    val client = runCats(OpenSearchClient[IO, CatsStream[IO]](ClientSettings.of(Root)))
    val index  = client.index(Products)
    List(index, index.named("written")).foreach { target =>
      runCats(target.dropIfExists): Unit
      runCats(target.create)
      put(target.name)
    }
    List.tabulate(Documents)(Shop.product).grouped(1000).foreach(products => runCats(index.saveAll(products)): Unit)
    runCats(index.refresh)
    runCats(client.close)
  end seed

  private def put(index: String): Unit =
    val settings = """{"index":{"refresh_interval":"-1","number_of_replicas":0,"translog":{"durability":"async"}}}"""
    val request  = HttpRequest
      .newBuilder(URI.create(s"$Root/$index/_settings"))
      .header("Content-Type", "application/json")
      .PUT(HttpRequest.BodyPublishers.ofString(settings))
      .build()
    val answer   = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    require(answer.statusCode == 200, answer.body)
  end put

  private def opensearch4s[F[*], S[*]](run: Run[F])(using Effect[F], StreamBridge[F, S]): ClientOps =
    new ClientOps:
      private val client  = run(OpenSearchClient[F, S](ClientSettings.of(Root)))
      private val index   = client.index(Products)
      private val written = index.named("written")

      def get(id: String): Any             = run(index.get(id)).get
      def search(limit: Int): Seq[Product] = run(index.search(Products.title.matches("keyboard")).filter(Products.inStock.isTrue).limit(limit).documents)

      def averages(): Double =
        run(index.search.aggregate((tags = Products.tags.terms(size = 50).aggregate((average = Products.price.avg)))).aggregations).tags.buckets
          .map(bucket => bucket.count + bucket.aggs.average.get)
          .sum

      def save(number: Int): Any                 = run(written.save(Shop.product(number)))
      def saveHundred(): Int                     = run(written.saveAll(batch)).written.size
      def update(id: String, price: Double): Any = run(index.update(id, Update.of[Product].set(_.price, price)))
      def products: Seq[Any]                     = search(Documents)
      def close(): Unit                          = run(client.close)

  private final class Elastic extends ClientOps:
    import ElasticDsl.*

    private val client = ElasticClient(JavaClient(ElasticProperties(Root)))

    private def await[A](answer: Future[Response[A]]): A = Await.result(answer, 30.seconds).result

    def get(id: String): Any = await(client.execute(ElasticDsl.get("products", id))).to[Product]

    def search(limit: Int): Seq[Any] =
      await(
        client.execute(ElasticDsl.search("products").query(boolQuery().must(matchQuery("title", "keyboard")).filter(termQuery("inStock", true))).limit(limit))
      ).to[Product]

    def averages(): Double =
      await(client.execute(ElasticDsl.search("products").size(0).aggs(termsAgg("tags", "tags").size(50).subAggregations(avgAgg("average", "price"))))).aggregations
        .result[Terms]("tags")
        .buckets
        .map(bucket => bucket.docCount + bucket.avg("average").value)
        .sum

    def save(number: Int): Any =
      val product = Shop.product(number)
      await(client.execute(indexInto("written").id(product.id).doc(product)))

    def saveHundred(): Int = await(client.execute(bulk(batch.map(product => indexInto("written").id(product.id).doc(product))))).successes.size

    def update(id: String, price: Double): Any = await(client.execute(updateById("products", id).doc("price" -> price)))
    def products: Seq[Any]                     = search(Documents)
    def close(): Unit                          = Await.result(client.close(), 30.seconds)
  end Elastic

  private final class Java extends ClientOps:
    private val client = JavaShop(Host, Port)

    def get(id: String): Any                   = client.get(id)
    def search(limit: Int): Seq[JavaProduct]   = client.search(limit).asScala.toSeq
    def averages(): Double                     = client.averages()
    def save(number: Int): Any                 = client.save(Shop.toJava(Shop.product(number)))
    def saveHundred(): Int                     = client.saveAll(javaBatch).toInt
    def update(id: String, price: Double): Any = client.update(id, price)
    def products: Seq[Any]                     = search(Documents)
    def close(): Unit                          = client.close()
  end Java

end ClientOps
