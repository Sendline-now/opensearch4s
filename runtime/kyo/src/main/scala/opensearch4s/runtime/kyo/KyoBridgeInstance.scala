package opensearch4s.runtime.kyo

import java.util.concurrent.atomic.AtomicReference

import kyo.*

import opensearch4s.{StreamBridge, Streamable}

trait KyoBridgeInstance:

  given streamable: [A] => (emitTag: Tag[Emit[Chunk[A]]]) => Streamable[KStream, A] = KyoBridgeInstance.KyoStreamable(emitTag)

  given kyoBridge: StreamBridge[KIO, KStream]:
    private def tagOf[A](evidence: Streamable[KStream, A]): Tag[Emit[Chunk[A]]] =
      evidence match
        case derived: KyoBridgeInstance.KyoStreamable[A @unchecked] => derived.emitTag
        case _                                                      =>
          throw UnsupportedOperationException(
            "opensearch4s-kyo streams need the Streamable it derives itself, which carries the kyo Tag of the element type. " +
              "Call the streaming method at a concrete element type so the given can be derived."
          )

    def paged[R, A](acquire: KIO[R])(release: R => KIO[Unit])(next: R => KIO[Option[List[A]]])(using evidence: Streamable[KStream, A]): KStream[A] =
      given Tag[Emit[Chunk[A]]] = tagOf(evidence)

      val opened = Scope.acquireRelease(acquire)(release).map { resource =>
        Stream[A, Async & Abort[Throwable]] {
          Loop.foreach {
            next(resource).map {
              case Some(page) => Emit.valueWith(Chunk.from(page))(Loop.continue)
              case None       => Loop.done
            }
          }
        }
      }

      Stream.unwrap(opened).handle(Scope.run)
    end paged

    def foldChunks[A, B](elements: KStream[A], chunkSize: Int, initial: B)(step: (B, List[A]) => KIO[B])(using evidence: Streamable[KStream, A]): KIO[B] =
      given Tag[Emit[Chunk[A]]] = tagOf(evidence)

      Sync.defer {
        val done = AtomicReference(initial)
        elements.rechunk(chunkSize).foreachChunk(chunk => step(done.get, chunk.toList).map(done.set)).andThen(done.get)
      }
    end foldChunks

object KyoBridgeInstance extends KyoBridgeInstance:
  private[kyo] final case class KyoStreamable[A](emitTag: Tag[Emit[Chunk[A]]]) extends Streamable[KStream, A]
