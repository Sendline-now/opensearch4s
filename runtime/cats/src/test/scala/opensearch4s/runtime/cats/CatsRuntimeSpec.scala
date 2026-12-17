package opensearch4s.runtime.cats

import fs2.Stream
import cats.effect.IO
import cats.effect.unsafe.implicits.global

import opensearch4s.testkit.ProtocolSpec.Book
import opensearch4s.testkit.{FakeBackend, RuntimeBehaviour}

import opensearch4s.runtime.cats.CatsInstances.given

final class CatsRuntimeSpec extends RuntimeBehaviour[IO, CatsStream[IO]]("cats-effect"):
  def run[A](fa: IO[A]): A                                       = fa.unsafeRunSync()
  def collect(stream: Stream[IO, Book]): IO[List[Book]]          = stream.compile.toList
  def take(stream: Stream[IO, Book], count: Int): IO[List[Book]] = stream.take(count).compile.toList
  def streamOf(books: List[Book]): Stream[IO, Book]              = Stream.emits(books)

  def cancelOnce(fa: IO[List[Book]])(ready: => Boolean): Unit =
    val fiber = fa.start.unsafeRunSync()
    eventually(ready shouldBe true)
    fiber.cancel.unsafeRunSync()

  "OpenSearchClientResource" should {
    "close the client, whatever happens inside" in {
      val backend = FakeBackend.inOrder()
      a[RuntimeException] should be thrownBy
        OpenSearchClientResource.fromBackend[IO](FakeBackend.Settings, backend).use(_ => IO.raiseError[Unit](RuntimeException("x"))).unsafeRunSync()
      backend.isClosed shouldBe true
    }
  }
