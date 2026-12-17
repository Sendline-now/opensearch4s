package opensearch4s.runtime.cats

import fs2.Stream
import cats.effect.kernel.Async

import opensearch4s.{StreamBridge, Streamable}

trait AsyncToBridgeInstance:

  given streamable: [F[*], A] => Streamable[CatsStream[F], A] = Streamable.instance

  given asyncBridge: [F[*]] => (F: Async[F]) => StreamBridge[F, CatsStream[F]]:
    def paged[R, A](acquire: F[R])(release: R => F[Unit])(next: R => F[Option[List[A]]])(using Streamable[CatsStream[F], A]): Stream[F, A] =
      Stream.bracket(acquire)(release).flatMap(resource => Stream.repeatEval(next(resource)).unNoneTerminate.flatMap(Stream.emits))

    def foldChunks[A, B](elements: Stream[F, A], chunkSize: Int, initial: B)(step: (B, List[A]) => F[B])(using Streamable[CatsStream[F], A]): F[B] =
      elements.chunkN(chunkSize).evalScan(initial)((done, chunk) => step(done, chunk.toList)).compile.lastOrError

object AsyncToBridgeInstance extends AsyncToBridgeInstance
