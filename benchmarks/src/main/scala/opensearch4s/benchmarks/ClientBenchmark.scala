package opensearch4s.benchmarks

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import scala.compiletime.uninitialized

import org.openjdk.jmh.annotations.*

@State(Scope.Benchmark)
@BenchmarkMode(Array(Mode.AverageTime))
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
class ClientBenchmark:
  import ClientOps.Documents

  @Param(Array("opensearch-java", "elastic4s", "opensearch4s-cats", "opensearch4s-zio", "opensearch4s-rapid", "opensearch4s-kyo"))
  var stack: String = uninitialized

  private val counter = AtomicInteger(0)

  private var client: ClientOps = uninitialized

  @Setup(Level.Trial)
  def setUp(): Unit =
    ClientOps.seed()
    client = ClientOps.named(stack)

    val native: Shop.Product => Any = if stack == "opensearch-java" then Shop.toJava else identity
    val expected                    = List.tabulate(Documents)(Shop.product).filter(_.inStock).map(native)
    require(client.products.toSet == expected.toSet, s"$stack does not read the products back")
    require(client.get("product-41") == native(Shop.product(41)), s"$stack reads another product")
    require(client.saveHundred() == 100, s"$stack does not save a hundred products")
    require(client.averages() > Documents, s"$stack does not count the tags")
  end setUp

  @TearDown(Level.Trial)
  def tearDown(): Unit = client.close()

  private def next(): Int = counter.getAndIncrement() % Documents

  @Benchmark def getOne(): Any         = client.get(s"product-${next()}")
  @Benchmark def searchTen(): Any      = client.search(10)
  @Benchmark def searchThousand(): Any = client.search(1000)
  @Benchmark def aggregate(): Any      = client.averages()
  @Benchmark def saveOne(): Any        = client.save(next())
  @Benchmark def saveHundred(): Any    = client.saveHundred()
  @Benchmark def updateOne(): Any      = client.update(s"product-${next()}", counter.get().toDouble + 0.5)
