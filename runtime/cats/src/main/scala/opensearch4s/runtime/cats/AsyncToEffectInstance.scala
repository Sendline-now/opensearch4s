package opensearch4s.runtime.cats

import java.util.concurrent.CompletableFuture

import scala.concurrent.duration.FiniteDuration

import cats.effect.kernel.Async

import opensearch4s.Effect

trait AsyncToEffectInstance:
  given asyncEffect: [F[*]] => (F: Async[F]) => Effect[F] = new Effect[F]:
    def pure[A](a: A): F[A]                                      = F.pure(a)
    def delay[A](a: => A): F[A]                                  = F.delay(a)
    def map[A, B](fa: F[A])(f: A => B): F[B]                     = F.map(fa)(f)
    def flatMap[A, B](fa: F[A])(f: A => F[B]): F[B]              = F.flatMap(fa)(f)
    def raiseError[A](error: Throwable): F[A]                    = F.raiseError(error)
    def handleErrorWith[A](fa: F[A])(f: Throwable => F[A]): F[A] = F.handleErrorWith(fa)(f)

    override def suspend[A](fa: => F[A]): F[A]                 = F.defer(fa)
    override def attempt[A](fa: F[A]): F[Either[Throwable, A]] = F.attempt(fa)

    def sleep(duration: FiniteDuration): F[Unit]             = F.sleep(duration)
    def fromFuture[A](future: => CompletableFuture[A]): F[A] = F.fromCompletableFuture(F.delay(future))

object AsyncToEffectInstance extends AsyncToEffectInstance
