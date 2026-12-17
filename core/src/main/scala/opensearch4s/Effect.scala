package opensearch4s

import java.util.concurrent.CompletableFuture

import scala.concurrent.duration.FiniteDuration

@annotation.implicitNotFound(
  "No Effect[${F}]. A runtime module supplies it: import opensearch4s.runtime.cats.CatsInstances.given, opensearch4s.runtime.zio.ZioInstances.given, " +
    "opensearch4s.runtime.kyo.KyoInstances.given or opensearch4s.runtime.rapid.RapidInstances.given"
)
trait Effect[F[*]]:
  def pure[A](a: A): F[A]
  def delay[A](a: => A): F[A]
  def map[A, B](fa: F[A])(f: A => B): F[B]
  def flatMap[A, B](fa: F[A])(f: A => F[B]): F[B]
  def raiseError[A](error: Throwable): F[A]
  def handleErrorWith[A](fa: F[A])(f: Throwable => F[A]): F[A]
  def sleep(duration: FiniteDuration): F[Unit]
  def fromFuture[A](future: => CompletableFuture[A]): F[A]

  def suspend[A](fa: => F[A]): F[A] = flatMap(delay(()))(_ => fa)
  def unit: F[Unit]                 = pure(())
  def void[A](fa: F[A]): F[Unit]    = map(fa)(_ => ())

  def attempt[A](fa: F[A]): F[Either[Throwable, A]] =
    handleErrorWith(
      map(fa) { a =>
        Right(a): Either[Throwable, A]
      }
    )(error => pure(Left(error)))

object Effect:
  inline def apply[F[*]](using F: Effect[F]): F.type = F
