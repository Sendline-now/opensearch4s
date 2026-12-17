package opensearch4s.fields

import scala.quoted.*
import scala.annotation.publicInBinary

import opensearch4s.json.{JsonCodec, ProductMacro}

object FieldMacro:

  inline def path[A, C](inline select: A => C, root: JsonCodec[A]): List[String] = ${ pathOf[A, C]('select, 'root) }

  @publicInBinary private[fields] def pathOf[A: Type, C: Type](select: Expr[A => C], root: Expr[JsonCodec[A]])(using Quotes): Expr[List[String]] =
    import quotes.reflect.*

    def fail(message: String): Nothing = report.errorAndAbort(message, select)

    def namesOf(term: Term): List[String] =
      def loop(current: Term, done: List[String], parameter: Option[Symbol]): List[String] =
        current match
          case Inlined(_, _, inner)                             => loop(inner, done, parameter)
          case Typed(inner, _)                                  => loop(inner, done, parameter)
          case Block(Nil, inner)                                => loop(inner, done, parameter)
          case Lambda(List(param), body)                        => loop(body, done, Some(param.symbol))
          case Select(qualifier, name)                          => loop(qualifier, name :: done, parameter)
          case start: Ident if parameter.contains(start.symbol) => done
          case other                                            => fail(s"Expected a field selector such as _.brand or _.maker.name, got: ${other.show}")

      loop(term, Nil, None)
    end namesOf

    def memberOf(owner: TypeRepr, name: String): TypeRepr =
      val symbol = owner.typeSymbol
      val known  = symbol.caseFields.map(_.name)

      val member = symbol.caseFields.find(_.name == name).getOrElse {
        if known.isEmpty
        then fail(s"'$name' is selected from ${owner.show}, which is not a case class. Map an Option or a collection of objects with field.obj or field.nested")
        else fail(s"'$name' is not a field of ${symbol.name}; its fields are ${known.mkString(", ")}")
      }

      if ProductMacro.params(symbol).find(_.name == name).exists(ProductMacro.isNotStored)
      then fail(s"'$name' of ${symbol.name} is @notStored, so no document holds it")

      owner.memberType(member).widen
    end memberOf

    val names = namesOf(select.asTerm)
    if names.isEmpty then fail("A field selector names at least one field, such as _.brand")

    val (_, _, segments) = names.foldLeft((TypeRepr.of[A], root.asExprOf[JsonCodec[?]], List.empty[Expr[String]])) { case ((owner, codec, done), name) =>
      val member = memberOf(owner, name)

      val next: Expr[JsonCodec[?]] =
        if done.sizeIs == names.size - 1
        then codec
        else
          member.asType match
            case '[t] => Expr.summon[JsonCodec[t]].getOrElse(fail(s"No JsonCodec[${member.show}], so the stored names of its fields are unknown"))

      (member, next, done :+ '{ $codec.fieldName(${ Expr(name) }) })
    }

    Expr.ofList(segments)
  end pathOf
