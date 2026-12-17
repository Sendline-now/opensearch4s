package opensearch4s.runtime.rapid

import java.util.concurrent.{CompletableFuture, ExecutionException}

import scala.concurrent.duration.FiniteDuration

import rapid.Task

import opensearch4s.Effect

trait TaskToEffectInstance:

  given rapidEffect: Effect[Task] = new Effect[Task]:
    def pure[A](a: A): Task[A]                                            = Task.pure(a)
    def delay[A](a: => A): Task[A]                                        = Task(a)
    def map[A, B](fa: Task[A])(f: A => B): Task[B]                        = fa.map(f)
    def flatMap[A, B](fa: Task[A])(f: A => Task[B]): Task[B]              = fa.flatMap(f)
    def raiseError[A](error: Throwable): Task[A]                          = Task.error(error)
    def handleErrorWith[A](fa: Task[A])(f: Throwable => Task[A]): Task[A] = fa.handleError(f)

    override def suspend[A](fa: => Task[A]): Task[A] = Task.defer(fa)

    def sleep(duration: FiniteDuration): Task[Unit] = Task.sleep(duration)

    def fromFuture[A](future: => CompletableFuture[A]): Task[A] =
      Task {
        val started = future
        try started.get()
        catch
          case interrupted: InterruptedException =>
            started.cancel(true): Unit
            throw interrupted
          case failed: ExecutionException        => throw Option(failed.getCause).getOrElse(failed)
      }

object TaskToEffectInstance extends TaskToEffectInstance
