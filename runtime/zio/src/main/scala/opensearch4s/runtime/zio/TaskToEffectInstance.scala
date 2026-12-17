package opensearch4s.runtime.zio

import java.util.concurrent.CompletableFuture

import scala.util.control.NonFatal
import scala.concurrent.duration.FiniteDuration

import zio.{Duration, Exit, Task, ZIO}

import opensearch4s.Effect

trait TaskToEffectInstance:
  given taskEffect: Effect[Task] = new Effect[Task]:
    def pure[A](a: A): Task[A]                               = ZIO.succeed(a)
    def delay[A](a: => A): Task[A]                           = ZIO.attempt(a)
    def map[A, B](fa: Task[A])(f: A => B): Task[B]           = fa.flatMap(a => TaskToEffectInstance.failing(Exit.succeed(f(a))))
    def flatMap[A, B](fa: Task[A])(f: A => Task[B]): Task[B] = fa.flatMap(a => TaskToEffectInstance.failing(f(a)))
    def raiseError[A](error: Throwable): Task[A]             = ZIO.fail(error)

    override def suspend[A](fa: => Task[A]): Task[A] = ZIO.suspend(fa)

    def sleep(duration: FiniteDuration): Task[Unit] = ZIO.sleep(Duration.fromScala(duration))

    def fromFuture[A](future: => CompletableFuture[A]): Task[A] =
      ZIO.uninterruptibleMask { restore =>
        ZIO.attempt(future).flatMap { started =>
          restore(ZIO.fromCompletionStage(started)).onInterrupt(ZIO.succeed(started.cancel(true)))
        }
      }

    def handleErrorWith[A](fa: Task[A])(f: Throwable => Task[A]): Task[A] =
      fa.catchAllCause { cause =>
        if cause.isInterrupted
        then ZIO.refailCause(cause)
        else
          cause.failureOption match
            case Some(error) => f(error)
            case None        => ZIO.refailCause(cause)
      }

object TaskToEffectInstance extends TaskToEffectInstance:
  private inline def failing[A](inline task: Task[A]): Task[A] =
    try task
    catch case NonFatal(error) => Exit.fail(error)
