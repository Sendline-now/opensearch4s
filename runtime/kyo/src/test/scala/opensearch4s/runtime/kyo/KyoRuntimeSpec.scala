package opensearch4s.runtime.kyo

import kyo.{Abort, AllowUnsafe, Duration, Fiber, KyoApp, Scope, Stream, Sync}

import opensearch4s.testkit.ProtocolSpec.Book
import opensearch4s.testkit.{FakeBackend, RuntimeBehaviour}

import scala.concurrent.duration.given
import opensearch4s.runtime.kyo.KyoInstances.given

final class KyoRuntimeSpec extends RuntimeBehaviour[KIO, KStream]("kyo"):
  given AllowUnsafe = AllowUnsafe.embrace.danger

  def run[A](fa: KIO[A]): A                                    = Sync.Unsafe.evalOrThrow(KyoApp.runAndBlock(Duration.fromScala(20.seconds))(fa))
  def collect(stream: KStream[Book]): KIO[List[Book]]          = stream.run.map(_.toList)
  def take(stream: KStream[Book], count: Int): KIO[List[Book]] = stream.take(count).run.map(_.toList)
  def streamOf(books: List[Book]): KStream[Book]               = Stream.init(books)

  def cancelOnce(fa: KIO[List[Book]])(ready: => Boolean): Unit =
    val fiber = run(Fiber.initUnscoped(fa))
    eventually(ready shouldBe true)
    run(fiber.interrupt): Unit

  "OpenSearchClientResource" should {
    "close the client, whatever happens inside" in {
      val backend = FakeBackend.inOrder()
      a[RuntimeException] should be thrownBy
        run(Scope.run(OpenSearchClientResource.fromBackend(FakeBackend.Settings, backend).map(_ => Abort.fail[Throwable](RuntimeException("x")))))
      backend.isClosed shouldBe true
    }
  }
