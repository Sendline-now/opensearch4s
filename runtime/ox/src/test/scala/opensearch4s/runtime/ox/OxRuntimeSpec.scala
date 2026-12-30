package opensearch4s.runtime.ox

import ox.flow.Flow
import ox.{forkCancellable, supervised}

import opensearch4s.testkit.ProtocolSpec.Book
import opensearch4s.testkit.{FakeBackend, RuntimeBehaviour}

import opensearch4s.runtime.ox.OxInstances.given

final class OxRuntimeSpec extends RuntimeBehaviour[Direct, DirectFlow]("ox"):
  def run[A](fa: Direct[A]): A                                       = supervised(fa)
  def collect(stream: DirectFlow[Book]): Direct[List[Book]]          = stream.runToList()
  def take(stream: DirectFlow[Book], count: Int): Direct[List[Book]] = stream.take(count).runToList()
  def streamOf(books: List[Book]): DirectFlow[Book]                  = Flow.fromIterable(books)

  def cancelOnce(fa: Direct[List[Book]])(ready: => Boolean): Unit =
    supervised {
      val fork = forkCancellable(fa)
      eventually(ready shouldBe true)
      val _    = fork.cancel()
    }

  "OpenSearchClientResource" should {
    "close the client, whatever happens inside" in {
      val backend = FakeBackend.inOrder()
      a[RuntimeException] should be thrownBy supervised[Unit] {
        val _ = OpenSearchClientResource.fromBackend(FakeBackend.Settings, backend)
        throw RuntimeException("x")
      }
      backend.isClosed shouldBe true
    }
  }
