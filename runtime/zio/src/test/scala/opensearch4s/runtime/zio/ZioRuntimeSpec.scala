package opensearch4s.runtime.zio

import zio.stream.ZStream
import zio.{Runtime, Task, Unsafe, ZIO}

import opensearch4s.testkit.ProtocolSpec.Book
import opensearch4s.testkit.{FakeBackend, RuntimeBehaviour}

import opensearch4s.runtime.zio.ZioInstances.given

final class ZioRuntimeSpec extends RuntimeBehaviour[Task, ZioStream]("ZIO"):
  def run[A](fa: Task[A]): A                                      = Unsafe.unsafe(unsafe => Runtime.default.unsafe.run(fa)(using summon, unsafe).getOrThrow()(using summon, unsafe))
  def collect(stream: ZioStream[Book]): Task[List[Book]]          = stream.runCollect.map(_.toList)
  def take(stream: ZioStream[Book], count: Int): Task[List[Book]] = stream.take(count.toLong).runCollect.map(_.toList)
  def streamOf(books: List[Book]): ZioStream[Book]                = ZStream.fromIterable(books)

  def cancelOnce(fa: Task[List[Book]])(ready: => Boolean): Unit =
    val fiber = run(fa.forkDaemon)
    eventually(ready shouldBe true)
    run(fiber.interrupt): Unit

  "OpenSearchClientResource" should {
    "close the client, whatever happens inside" in {
      val backend = FakeBackend.inOrder()
      a[Throwable] should be thrownBy
        run(ZIO.scoped(OpenSearchClientResource.fromBackend(FakeBackend.Settings, backend).flatMap(_ => ZIO.fail(RuntimeException("x")))))
      backend.isClosed shouldBe true
    }
  }
