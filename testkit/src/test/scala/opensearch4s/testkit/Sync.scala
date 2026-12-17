package opensearch4s.testkit

import java.util.concurrent.CompletableFuture

import scala.util.control.NonFatal
import scala.concurrent.duration.FiniteDuration

import opensearch4s.{Effect, StreamBridge, Streamable}

final class Sync[A](thunk: () => A):
  def unsafeRun(): A = thunk()

object Sync:
  type Listed[A] = Sync[List[A]]

  val sleeps: scala.collection.mutable.ListBuffer[FiniteDuration] = scala.collection.mutable.ListBuffer.empty

  given effect: Effect[Sync]:
    def pure[A](a: A): Sync[A]                                  = Sync(() => a)
    def delay[A](a: => A): Sync[A]                              = Sync(() => a)
    def map[A, B](fa: Sync[A])(f: A => B): Sync[B]              = Sync(() => f(fa.unsafeRun()))
    def flatMap[A, B](fa: Sync[A])(f: A => Sync[B]): Sync[B]    = Sync(() => f(fa.unsafeRun()).unsafeRun())
    def raiseError[A](error: Throwable): Sync[A]                = Sync(() => throw error)
    def sleep(duration: FiniteDuration): Sync[Unit]             = Sync(() => sleeps.addOne(duration): Unit)
    def fromFuture[A](future: => CompletableFuture[A]): Sync[A] = Sync(() => future.get)

    def handleErrorWith[A](fa: Sync[A])(f: Throwable => Sync[A]): Sync[A] =
      Sync { () =>
        try fa.unsafeRun()
        catch case NonFatal(error) => f(error).unsafeRun()
      }

  given bridge: StreamBridge[Sync, Listed]:
    def paged[R, A](acquire: Sync[R])(release: R => Sync[Unit])(next: R => Sync[Option[List[A]]])(using Streamable[Listed, A]): Listed[A] =
      Sync { () =>
        val resource = acquire.unsafeRun()
        try Iterator.continually(next(resource).unsafeRun()).takeWhile(_.isDefined).flatMap(_.get).toList
        finally release(resource).unsafeRun()
      }

    def foldChunks[A, B](elements: Listed[A], chunkSize: Int, initial: B)(step: (B, List[A]) => Sync[B])(using Streamable[Listed, A]): Sync[B] =
      Sync(() => elements.unsafeRun().grouped(chunkSize).foldLeft(initial)((done, chunk) => step(done, chunk).unsafeRun()))

  given streamable: [A] => Streamable[Listed, A] = new Streamable[Listed, A] {}
