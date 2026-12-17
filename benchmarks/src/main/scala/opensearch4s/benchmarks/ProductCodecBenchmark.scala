package opensearch4s.benchmarks

import java.util.concurrent.TimeUnit
import java.nio.charset.StandardCharsets.UTF_8

import io.circe.syntax.*
import zio.json.{DecoderOps, DeriveJsonCodec, EncoderOps, JsonCodec as ZioJsonCodec}
import org.openjdk.jmh.annotations.*
import com.github.plokhotnyuk.jsoniter_scala.macros.{CodecMakerConfig, JsonCodecMaker}
import com.github.plokhotnyuk.jsoniter_scala.core.{readFromArray, writeToArray, JsonValueCodec}

import opensearch4s.json.JsonBytes
import opensearch4s.benchmarks.Shop.{Maker, Product}
import opensearch4s.benchmarks.sdk.{JavaProduct, JavaShop}

@State(Scope.Benchmark)
@BenchmarkMode(Array(Mode.AverageTime))
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class ProductCodecBenchmark:
  private given jsoniter: JsonValueCodec[Product] = JsonCodecMaker.make(CodecMakerConfig)
  private given ZioJsonCodec[Maker]               = DeriveJsonCodec.gen
  private given ZioJsonCodec[Product]             = DeriveJsonCodec.gen

  private val product = Shop.product(42)
  private val bean    = Shop.toJava(product)
  private val bytes   = JsonBytes.write(product)

  @Setup
  def check(): Unit =
    require(readOpensearch4s() == product, "opensearch4s does not read the product back")
    require(readJsoniter() == product, "jsoniter-scala does not read the product back")
    require(readCirce() == product, "circe does not read the product back")
    require(readZioJson() == product, "zio-json does not read the product back")
    require(readJackson() == bean, "Jackson does not read the product back")
    List(writeOpensearch4s(), writeJsoniter(), writeCirce(), writeZioJson(), writeJackson()).foreach { written =>
      require(JsonBytes.read[Product](written) == product, s"another product is written: ${String(written, UTF_8)}")
    }

  @Benchmark def readOpensearch4s(): Product = JsonBytes.read[Product](bytes)
  @Benchmark def readJsoniter(): Product     = readFromArray[Product](bytes)
  @Benchmark def readCirce(): Product        = io.circe.parser.decode[Product](String(bytes, UTF_8)).fold(throw _, identity)
  @Benchmark def readZioJson(): Product      = String(bytes, UTF_8).fromJson[Product].fold(sys.error, identity)
  @Benchmark def readJackson(): JavaProduct  = JavaShop.MAPPER.readValue(bytes, classOf[JavaProduct])

  @Benchmark def writeOpensearch4s(): Array[Byte] = JsonBytes.write(product)
  @Benchmark def writeJsoniter(): Array[Byte]     = writeToArray(product)
  @Benchmark def writeCirce(): Array[Byte]        = product.asJson.noSpaces.getBytes(UTF_8)
  @Benchmark def writeZioJson(): Array[Byte]      = product.toJson.getBytes(UTF_8)
  @Benchmark def writeJackson(): Array[Byte]      = JavaShop.MAPPER.writeValueAsBytes(bean)
