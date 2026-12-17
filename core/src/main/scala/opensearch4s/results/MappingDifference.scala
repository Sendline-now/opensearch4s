package opensearch4s.results

final case class MappingDifference private[opensearch4s] (index: String, path: String, declared: String, served: Option[String], isPermanent: Boolean):
  override def toString: String = s"$path is ${served.getOrElse("absent")} in $index and $declared in the definition"
