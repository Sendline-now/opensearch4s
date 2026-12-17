package opensearch4s.runtime.rapid

import java.util.concurrent.atomic.AtomicReference

import rapid.{Pull, Step, Stream, Task}

import opensearch4s.{StreamBridge, Streamable}

trait TaskToBridgeInstance:

  given streamable: [A] => Streamable[RapidStream, A] = Streamable.instance

  given taskBridge: StreamBridge[Task, RapidStream]:
    def paged[R, A](acquire: Task[R])(release: R => Task[Unit])(next: R => Task[Option[List[A]]])(using Streamable[RapidStream, A]): Stream[A] =
      Stream(acquire.map { resource =>
        val unread = AtomicReference(List.empty[A])

        def emitting(elements: List[A]): Step[A] =
          elements match
            case Nil          => Step.Skip
            case head :: tail =>
              unread.set(tail)
              Step.Emit(head)

        val step = Task.defer {
          if unread.get.nonEmpty
          then Task.pure(emitting(unread.get))
          else next(resource).map(_.fold(Step.Stop)(emitting))
        }

        Pull(step, release(resource))
      })
    end paged

    def foldChunks[A, B](elements: Stream[A], chunkSize: Int, initial: B)(step: (B, List[A]) => Task[B])(using Streamable[RapidStream, A]): Task[B] =
      elements.chunk(chunkSize).fold(initial)((done, chunk) => step(done, chunk.toList))

object TaskToBridgeInstance extends TaskToBridgeInstance
