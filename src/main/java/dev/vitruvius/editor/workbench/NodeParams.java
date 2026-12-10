package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * The numeric parameters of each node, named like the input socket they stand in for ("count", "size", "offset").
 * Expressions and ch() references address them by these names; a vector parameter takes a component: "size.y".
 */
public final class NodeParams {
    private NodeParams() {}

    /** One parameter. {@code vector} parameters hold a Vec3d, the others a double (whole numbers for int fields). */
    public record Param(String name, boolean vector, Function<Node,Object> get, BiConsumer<Node,Object> set) {
        public double scalar(Node n) { return ((Number)get.apply(n)).doubleValue(); }
        public Vec3d vec(Node n) { return (Vec3d)get.apply(n); }
    }

    private static Param value(String name) { return new Param(name,false,n->n.value,(n,v)->n.value=(Double)v); }
    private static Param mathA() { return new Param("a",false,n->n.mathA,(n,v)->n.mathA=(Double)v); }
    private static Param mathC() { return new Param("c",false,n->n.mathC,(n,v)->n.mathC=(Double)v); }
    private static Param vector(String name) { return new Param(name,true,n->n.vector,(n,v)->n.vector=(Vec3d)v); }
    private static Param other(String name) { return new Param(name,true,n->n.otherVector,(n,v)->n.otherVector=(Vec3d)v); }
    private static Param third() { return new Param("third",true,n->n.thirdVector,(n,v)->n.thirdVector=(Vec3d)v); }
    private static Param component(String name,int axis) {
        return new Param(name,false,n->n.vector.get(axis),(n,v)->n.vector=n.vector.with(axis,(Double)v));
    }
    private static Param integer(String name,Function<Node,Integer> get,BiConsumer<Node,Integer> set) {
        return new Param(name,false,n->(double)get.apply(n),(n,v)->set.accept(n,(int)Math.round((Double)v)));
    }
    private static Param count() { return integer("count",n->n.count,(n,v)->n.count=v); }
    private static Param axis() { return integer("axis",n->n.axis,(n,v)->n.axis=Math.clamp(v,0,2)); }

    /** The parameters of a node, in inspector order. */
    public static List<Param> of(Node n) {
        return switch (n.op) {
            case NUMBER, NUMBER_INPUT -> List.of(value("value"));
            case VECTOR_INPUT -> List.of(vector("vector"));
            case ADD, SUBTRACT, MULTIPLY, DIVIDE -> List.of(value("b"));
            case MATH -> List.of(mathA(),value("b"),mathC());
            case VECTOR_MATH -> List.of(vector("vector"),other("other"),third(),value("factor"));
            case VECTOR_MEASURE -> List.of(vector("vector"),other("other"));
            case VECTOR -> List.of(component("x",0),component("y",1),component("z",2));
            case SEPARATE_XYZ -> List.of(vector("vector"));
            case COMPONENT -> List.of(axis());
            case SURFACE -> List.of(axis(),value("direction"));
            case SHAPE -> List.of(vector("size"),integer("thickness",x->x.thickness,(x,v)->x.thickness=v),
                    integer("param1",x->x.param1,(x,v)->x.param1=v),integer("param2",x->x.param2,(x,v)->x.param2=v),axis());
            case TRANSFORM -> List.of(vector("offset"),integer("turnsX",x->x.turnsX,(x,v)->x.turnsX=v),
                    integer("turns",x->x.turns,(x,v)->x.turns=v),integer("turnsZ",x->x.turnsZ,(x,v)->x.turnsZ=v));
            case ARRAY -> List.of(vector("step"),count());
            case CLIP -> List.of(vector("center"),other("direction"),value("distance"));
            case SCATTER -> List.of(count(),integer("seed",x->x.seed,(x,v)->x.seed=v));
            case SWITCH -> List.of(value("index"));
            default -> List.of();
        };
    }

    public static Optional<Param> find(Node n,String name) {
        return of(n).stream().filter(p->p.name.equals(name)).findFirst();
    }

    /** A parameter key split into name and component: "size.y" is ("size", 1); "count" is ("count", -1). */
    public record Key(String name, int component) {
        public static Key parse(String key) {
            int dot = key.lastIndexOf('.');
            if (dot > 0 && dot == key.length()-2) {
                int axis = "xyz".indexOf(Character.toLowerCase(key.charAt(dot+1)));
                if (axis >= 0) return new Key(key.substring(0,dot),axis);
            }
            return new Key(key,-1);
        }
        @Override public String toString() { return component < 0 ? name : name + "." + "xyz".charAt(component); }
    }

    /** Sets parameter {@code key} ("count", "size.y") of {@code n} to {@code value}. */
    public static void assign(Node n,String key,double value) {
        Key k = Key.parse(key);
        Param p = find(n,k.name).orElseThrow(() -> new IllegalArgumentException(n.name + " has no parameter " + key));
        if (k.component >= 0) p.set.accept(n,p.vec(n).with(k.component,value));
        else p.set.accept(n,value);
    }

    /** Whether {@code key} names a parameter of {@code n} that an expression can drive. */
    public static boolean accepts(Node n,String key) {
        Key k = Key.parse(key);
        return find(n,k.name).map(p->p.vector == (k.component >= 0)).orElse(false);
    }
}
