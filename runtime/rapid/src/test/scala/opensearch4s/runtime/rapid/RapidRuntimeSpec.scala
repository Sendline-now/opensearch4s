package opensearch4s.runtime.rapid

import rapid.{Stream, Task}

import opensearch4s.testkit.ProtocolSpec.Book
import opensearch4s.testkit.{FakeBackend, RuntimeBehaviour}

import opensearch4s.runtime.rapid.RapidInstances.given

final class RapidRuntimeSpec extends RuntimeBehaviour[Task, RapidStream]("rapid"):
  def run[A](fa: Task[A]): A                                   = fa.sync()
  def collect(stream: Stream[Book]): Task[List[Book]]          = stream.toList
  def take(stream: Stream[Book], count: Int): Task[List[Book]] = stream.take(count).toList
  def streamOf(books: List[Book]): Stream[Book]                = Stream.emits(books)

  def cancelOnce(fa: Task[List[Book]])(ready: => Boolean): Unit =
    val fiber = fa.start.sync()
    eventually(ready shouldBe true)
    fiber.cancel.sync(): Unit

  "OpenSearchClientResource" should {
    "close the client, whatever happens inside" in {
      val backend = FakeBackend.inOrder()
      a[RuntimeException] should be thrownBy
        OpenSearchClientResource.fromBackend[Unit](FakeBackend.Settings, backend)(_ => throw RuntimeException("x")).sync()
      backend.isClosed shouldBe true
    }
  }
