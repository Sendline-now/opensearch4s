package opensearch4s.runtime.kyo

import java.util.concurrent.CompletableFuture

import scala.util.control.NonFatal
import scala.concurrent.duration.FiniteDuration

import kyo.*

import opensearch4s.Effect

trait KyoEffectInstance:

  given kyoEffect: Effect[KIO] = new Effect[KIO]:
    def pure[A](a: A): KIO[A]                                          = a
    def delay[A](a: => A): KIO[A]                                      = Sync.defer(Abort.catching(a))
    def map[A, B](fa: KIO[A])(f: A => B): KIO[B]                       = fa.map(a => Abort.catching(f(a)))
    def flatMap[A, B](fa: KIO[A])(f: A => KIO[B]): KIO[B]              = fa.map(a => KyoEffectInstance.failing(f(a)))
    def raiseError[A](error: Throwable): KIO[A]                        = Abort.fail(error)
    def handleErrorWith[A](fa: KIO[A])(f: Throwable => KIO[A]): KIO[A] = Abort.recover[Throwable](f, f)(fa)

    override def suspend[A](fa: => KIO[A]): KIO[A] = Sync.defer(fa)

    def sleep(duration: FiniteDuration): KIO[Unit] = Async.sleep(Duration.fromScala(duration))

    def fromFuture[A](future: => CompletableFuture[A]): KIO[A] =
      Sync.defer {
        Abort.catching[Throwable] {
          val started = future
          Sync.ensure(Sync.defer(started.cancel(true): Unit))(Abort.catching[Throwable](Async.fromCompletableFuture(started)))
        }
      }

object KyoEffectInstance extends KyoEffectInstance:
  private inline def failing[A](inline fa: KIO[A]): KIO[A] =
    try fa
    catch case NonFatal(error) => Abort.fail(error)
