import sbt.*

object DocSnippets {
  private val ReadmePrelude =
    """  lazy val books = client.index(Books)
      |""".stripMargin

  private val GuidePrelude =
    """  import IndexesDoc.*
      |  import opensearch4s.*
      |  import java.time.{LocalDate, ZoneId}
      |  def dune: Book = ???
      |  def emma: Book = ???
      |""".stripMargin

  private val Shared =
    """package snippets
      |
      |import cats.effect.{Async, IO}
      |import cats.syntax.all.*
      |
      |import opensearch4s.OpenSearchClient
      |import opensearch4s.runtime.cats.{CatsStream, OpenSearchClientResource}
      |import opensearch4s.runtime.cats.CatsInstances.given
      |
      |""".stripMargin

  private val OwnModel = Set("indexes", "getting-started", "json", "coming-from-elastic4s")

  def generate(root: File, target: File): Seq[File] = {
    val guides = (root / "docs" * "*.md").get().filterNot(_.name == "README.md").sortBy(_.name)
    val readme = write(target, "Readme", ReadmePrelude, blocksOf(root / "README.md"))

    readme +: guides.map { guide =>
      val base = guide.name.stripSuffix(".md")
      write(target, base.split('-').map(_.capitalize).mkString, if (OwnModel(base)) "" else GuidePrelude, blocksOf(guide))
    }
  }

  private def write(target: File, name: String, prelude: String, blocks: Seq[String]): File = {
    val file = target / s"${name}Doc.scala"
    val body = blocks.map(_.linesIterator.map(line => if (line.isEmpty) line else s"  $line").mkString("\n")).mkString("\n\n")
    IO.write(
      file,
      s"${Shared}object ${name}Doc:\n  def client: OpenSearchClient[IO, CatsStream[IO]] = ???\n  def currentToken(): String = ???\n$prelude\n$body\n"
    )
    file
  }

  private def blocksOf(document: File): Seq[String] =
    IO.read(document)
      .replace("\r\n", "\n")
      .split("```")
      .toSeq
      .zipWithIndex
      .collect {
        case (block, index) if index % 2 == 1 && block.startsWith("scala\n") => block.stripPrefix("scala\n").stripSuffix("\n")
      }
      .filterNot(_.startsWith("libraryDependencies"))
      .filterNot(_.startsWith("\"now.sendline\""))
}
