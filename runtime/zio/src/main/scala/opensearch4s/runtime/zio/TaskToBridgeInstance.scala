package opensearch4s.runtime.zio

import zio.stream.ZStream
import zio.{Chunk, Task, ZIO}

import opensearch4s.{StreamBridge, Streamable}

trait TaskToBridgeInstance:

  given streamable: [A] => Streamable[ZioStream, A] = Streamable.instance

  given taskBridge: StreamBridge[Task, ZioStream]:
    def paged[R, A](acquire: Task[R])(release: R => Task[Unit])(next: R => Task[Option[List[A]]])(using Streamable[ZioStream, A]): ZStream[Any, Throwable, A] =
      ZStream.acquireReleaseWith(acquire)(release(_).orDie).flatMap { resource =>
        ZStream.repeatZIOChunkOption {
          next(resource).mapError(Some(_)).flatMap {
            case Some(page) => ZIO.succeed(Chunk.fromIterable(page))
            case None       => ZIO.fail(None)
          }
        }
      }

    def foldChunks[A, B](elements: ZStream[Any, Throwable, A], chunkSize: Int, initial: B)(
        step: (B, List[A]) => Task[B]
    )(using Streamable[ZioStream, A]): Task[B] =
      elements.grouped(chunkSize).runFoldZIO(initial)((done, chunk) => step(done, chunk.toList))

object TaskToBridgeInstance extends TaskToBridgeInstance
