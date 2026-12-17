package opensearch4s.search

import scala.quoted.*
import scala.deriving.Mirror
import scala.annotation.publicInBinary

import opensearch4s.json.{JsonCodec, JsonCodecConfig, ProductDerivation, ProductMacro}

@annotation.implicitNotFound("${B} cannot be read out of a ${A} document")
final class View[A, B] private (names: Array[String], mirror: Mirror.ProductOf[B], codecs: () => Array[JsonCodec[Any]]):
  private[opensearch4s] def codec(entity: JsonCodec[A]): JsonCodec[B] =
    ProductDerivation.build[B](mirror, names, names.map(entity.fieldName), Array.empty, JsonCodecConfig.Default, Map.empty, codecs)

object View:
  inline given derived: [A, B] => View[A, B] = ${ derivedOf[A, B] }

  @publicInBinary private[search] def make[A, B](names: Array[String], mirror: Mirror.ProductOf[B], codecs: () => Array[JsonCodec[Any]]): View[A, B] =
    new View(names, mirror, codecs)

  @publicInBinary private[search] object Tuples extends Mirror.Product:
    def fromProduct(product: Product): MirroredMonoType = Tuple.fromProduct(product).asInstanceOf[MirroredMonoType]

  @publicInBinary private[search] def derivedOf[A: Type, B: Type](using Quotes): Expr[View[A, B]] =
    import quotes.reflect.*

    def fail(message: String): Nothing = report.errorAndAbort(message)

    val entity = TypeRepr.of[A]
    val view   = TypeRepr.of[B].dealias
    val fields = entity.typeSymbol.caseFields

    def elementsOf(tuple: TypeRepr): List[TypeRepr] =
      tuple.dealias match
        case AppliedType(constructor, args) if defn.isTupleClass(constructor.typeSymbol)       => args
        case AppliedType(constructor, List(head, tail)) if constructor.typeSymbol.name == "*:" => head :: elementsOf(tail)
        case _                                                                                 => Nil

    val (requested, mirror) = view match
      case AppliedType(constructor, List(names, values)) if constructor.typeSymbol == TypeRepr.of[NamedTuple.NamedTuple].typeSymbol =>
        val labels = elementsOf(names).collect { case ConstantType(StringConstant(name)) => name }
        (labels.zip(elementsOf(values)), '{ Tuples.asInstanceOf[Mirror.ProductOf[B]] })

      case _ =>
        val owner = view.typeSymbol
        if !owner.flags.is(Flags.Case) then fail(s"selectAs takes a named tuple such as (title: String, price: Double) or a case class, not ${view.show}")
        val found = Expr.summon[Mirror.ProductOf[B]].getOrElse(fail(s"${view.show} cannot be built from its fields"))
        (owner.caseFields.map(field => (field.name, view.memberType(field))), found)

    if requested.isEmpty then fail("selectAs needs at least one field")

    val codecs = requested.map { (name, tpe) =>
      val member = fields.find(_.name == name).getOrElse {
        fail(s"'$name' is not a field of ${entity.typeSymbol.name}; its fields are ${fields.map(_.name).mkString(", ")}")
      }

      if ProductMacro.params(entity.typeSymbol).find(_.name == name).exists(ProductMacro.isNotStored)
      then fail(s"'$name' of ${entity.typeSymbol.name} is @notStored, so no document holds it")

      val declared = entity.memberType(member)
      if !(declared =:= tpe) then fail(s"'$name' is ${declared.show} on ${entity.typeSymbol.name}, but selectAs asks for ${tpe.show}")

      tpe.asType match
        case '[t] =>
          val codec = Expr.summon[JsonCodec[t]].getOrElse(fail(s"No JsonCodec[${tpe.show}] for '$name'"))
          '{ $codec.asInstanceOf[JsonCodec[Any]] }
    }

    '{ make[A, B](Array[String](${ Varargs(requested.map((name, _) => Expr(name))) }*), $mirror, () => Array[JsonCodec[Any]](${ Varargs(codecs) }*)) }
  end derivedOf
