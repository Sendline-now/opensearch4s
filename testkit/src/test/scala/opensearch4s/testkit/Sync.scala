package opensearch4s.testkit

import java.util.concurrent.CompletableFuture

import scala.annotation.tailrec
import scala.util.control.NonFatal
import scala.concurrent.duration.FiniteDuration

import bridge4s.{ExitCase, Fiber}

import opensearch4s.{Effect, StreamBridge, Streamable}

final class Sync[A](thunk: () => A):
  def unsafeRun(): A = thunk()

object Sync:
  type Listed[A] = Sync[List[A]]

  val sleeps: scala.collection.mutable.ListBuffer[FiniteDuration] = scala.collection.mutable.ListBuffer.empty

  given effect: Effect[Sync]:
    def pure[A](a: A): Sync[A]                                             = Sync(() => a)
    def delay[A](a: => A): Sync[A]                                         = Sync(() => a)
    def map[A, B](fa: Sync[A])(f: A => B): Sync[B]                         = Sync(() => f(fa.unsafeRun()))
    def flatMap[A, B](fa: Sync[A])(f: A => Sync[B]): Sync[B]               = Sync(() => f(fa.unsafeRun()).unsafeRun())
    def raiseError[A](error: Throwable): Sync[A]                           = Sync(() => throw error)
    def sleep(duration: FiniteDuration): Sync[Unit]                        = Sync(() => sleeps.addOne(duration): Unit)
    def fromCompletableFuture[A](future: => CompletableFuture[A]): Sync[A] = Sync(() => future.get)
    def race[A, B](first: Sync[A], second: Sync[B]): Sync[Either[A, B]]    = Sync(() => throw AssertionError("unexpected race"))
    def start[A](fa: Sync[A]): Sync[Fiber[Sync, A]]                        = Sync(() => throw AssertionError("unexpected fiber"))
    def uncancelable[A](fa: Sync[A]): Sync[A]                              = fa
    def interruptible[A](body: => A): Sync[A]                              = Sync(() => body)

    def handleErrorWith[A](fa: Sync[A])(f: Throwable => Sync[A]): Sync[A] =
      Sync { () =>
        try fa.unsafeRun()
        catch case NonFatal(error) => f(error).unsafeRun()
      }

    def tailRecM[A, B](initial: A)(f: A => Sync[Either[A, B]]): Sync[B] =
      Sync { () =>
        @tailrec
        def loop(state: A): B =
          f(state).unsafeRun() match
            case Left(next)   => loop(next)
            case Right(value) => value
        loop(initial)
      }

    def guaranteeCase[A](fa: Sync[A])(finalizer: ExitCase => Sync[Unit]): Sync[A] =
      Sync { () =>
        val ended = attempt(fa).unsafeRun()
        runFinalizer(ended.fold(ExitCase.Errored(_), _ => ExitCase.Succeeded), finalizer).unsafeRun()
        ended.fold(throw _, identity)
      }

    def bracketCase[A, B](acquire: Sync[A])(use: A => Sync[B])(release: (A, ExitCase) => Sync[Unit]): Sync[B] =
      flatMap(acquire)(a => guaranteeCase(suspend(use(a)))(exitCase => release(a, exitCase)))

  given bridge: StreamBridge[Sync, Listed]:
    def unfoldChunks[R, A](acquire: Sync[R])(release: (R, ExitCase) => Sync[Unit])(pull: R => Sync[Option[IndexedSeq[A]]])(using Streamable[Listed, A]): Listed[A] =
      effect.bracketCase(acquire)(resource => Sync(() => Iterator.continually(pull(resource).unsafeRun()).takeWhile(_.isDefined).flatMap(_.get).toList))(release)

    def foldChunks[A, B](elements: Listed[A], chunkSize: Int, initial: B)(step: (B, IndexedSeq[A]) => Sync[B])(using Streamable[Listed, A]): Sync[B] =
      Sync(() => elements.unsafeRun().grouped(chunkSize).foldLeft(initial)((done, chunk) => step(done, chunk.toIndexedSeq).unsafeRun()))

  given streamable: [A] => Streamable[Listed, A] = new Streamable[Listed, A] {}
