package net.bytebuddy.pool;

import net.bytebuddy.description.annotation.AnnotationList;
import net.bytebuddy.description.type.TypeDefinition;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.ClassFileLocator;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.TypeReference;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

public class TypePoolDefaultInnerClassTypeAnnotationTest {

    private static final String FOO = "foo";

    private static final String TYPE_NAME = "net.bytebuddy.test.Sample";

    private static final String OUTER = Type.getInternalName(TypePoolDefaultInnerClassTypeAnnotationTest.class);

    private static TypeDescription.Generic describe(Class<?> type, String signature, String... typePath) {
        return describe(Type.getDescriptor(type), signature, typePath);
    }

    private static TypeDescription.Generic describe(String descriptor, String signature, String... typePath) {
        ClassWriter classWriter = new ClassWriter(0);
        classWriter.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, TYPE_NAME.replace('.', '/'), null, "java/lang/Object", null);
        FieldVisitor fieldVisitor = classWriter.visitField(Opcodes.ACC_PUBLIC, FOO, descriptor, signature, null);
        for (String path : typePath) {
            fieldVisitor.visitTypeAnnotation(TypeReference.newTypeReference(TypeReference.FIELD).getValue(),
                    TypePath.fromString(path),
                    Type.getDescriptor(SampleAnnotation.class),
                    true).visitEnd();
        }
        fieldVisitor.visitEnd();
        classWriter.visitEnd();
        return TypePool.Default.of(new ClassFileLocator.Compound(
                ClassFileLocator.Simple.of(TYPE_NAME, classWriter.toByteArray()),
                ClassFileLocator.ForClassLoader.of(TypePoolDefaultInnerClassTypeAnnotationTest.class.getClassLoader())))
                .describe(TYPE_NAME).resolve().getDeclaredFields().getOnly().getType();
    }

    private static void assertAnnotated(TypeDescription.Generic type, boolean annotated) {
        AnnotationList annotations = type.getDeclaredAnnotations();
        assertThat(annotations.size(), is(annotated ? 1 : 0));
        assertThat(annotations.isAnnotationPresent(SampleAnnotation.class), is(annotated));
    }

    @Test
    public void testGenericInnerClass() throws Exception {
        TypeDescription.Generic type = describe(Inner.class, "L" + OUTER + "$Inner<Ljava/lang/String;>;", ".");
        assertThat(type.getSort(), is(TypeDefinition.Sort.PARAMETERIZED));
        assertAnnotated(type, true);
        assertAnnotated(type.getTypeArguments().getOnly(), false);
    }

    @Test
    public void testGenericInnerClassTypeArgument() throws Exception {
        TypeDescription.Generic type = describe(Inner.class, "L" + OUTER + "$Inner<Ljava/lang/String;>;", ".0;");
        assertAnnotated(type, false);
        assertAnnotated(type.getTypeArguments().getOnly(), true);
    }

    @Test
    public void testGenericInnerClassAsTypeArgument() throws Exception {
        TypeDescription.Generic type = describe(Inner.class,
                "L" + OUTER + "$Inner<L" + OUTER + "$Inner<Ljava/lang/String;>;>;",
                ".0;.", ".0;.0;");
        assertAnnotated(type, false);
        assertAnnotated(type.getTypeArguments().getOnly(), true);
        assertAnnotated(type.getTypeArguments().getOnly().getTypeArguments().getOnly(), true);
    }

    @Test
    public void testGenericInnerClassArray() throws Exception {
        TypeDescription.Generic type = describe(Inner[].class, "[L" + OUTER + "$Inner<Ljava/lang/String;>;", "[.");
        assertAnnotated(type, false);
        assertAnnotated(type.getComponentType(), true);
    }

    @Test
    public void testGenericInnerClassOfInnerClass() throws Exception {
        TypeDescription.Generic type = describe(Intermediate.Deep.class,
                "L" + OUTER + "$Intermediate$Deep<Ljava/lang/String;>;",
                "..", "..0;");
        assertAnnotated(type, true);
        assertAnnotated(type.getTypeArguments().getOnly(), true);
    }

    @Test
    public void testGenericStaticNestedClass() throws Exception {
        TypeDescription.Generic type = describe(Nested.class, "L" + OUTER + "$Nested<Ljava/lang/String;>;", "", "0;");
        assertAnnotated(type, true);
        assertAnnotated(type.getTypeArguments().getOnly(), true);
    }

    @Test
    public void testInnerClassOfGenericInnerClass() throws Exception {
        TypeDescription.Generic type = describe(Inner.Leaf.class,
                "L" + OUTER + "$Inner<Ljava/lang/String;>.Leaf<Ljava/lang/String;>;",
                "..", "..0;");
        assertThat(type.getSort(), is(TypeDefinition.Sort.PARAMETERIZED));
        assertAnnotated(type, true);
        assertAnnotated(type.getTypeArguments().getOnly(), true);
        assertAnnotated(type.getOwnerType(), false);
    }

    @Test
    public void testOwnerOfInnerClassOfGenericInnerClass() throws Exception {
        TypeDescription.Generic type = describe(Inner.Leaf.class,
                "L" + OUTER + "$Inner<Ljava/lang/String;>.Leaf<Ljava/lang/String;>;",
                ".", ".0;");
        assertAnnotated(type, false);
        assertAnnotated(type.getTypeArguments().getOnly(), false);
        assertAnnotated(type.getOwnerType(), true);
        assertAnnotated(type.getOwnerType().getTypeArguments().getOnly(), true);
    }

    @Test
    public void testInnerClassOfGenericStaticNestedClass() throws Exception {
        TypeDescription.Generic type = describe(Nested.Leaf.class, "L" + OUTER + "$Nested<Ljava/lang/String;>.Leaf;", ".");
        assertThat(type.getSort(), is(TypeDefinition.Sort.PARAMETERIZED));
        assertAnnotated(type, true);
        assertAnnotated(type.getOwnerType(), false);
    }

    @Test
    public void testNonGenericOwnerOfGenericInnerClass() throws Exception {
        TypeDescription.Generic type = describe(Inner.class, "L" + OUTER + "$Inner<Ljava/lang/String;>;", "");
        assertAnnotated(type, false);
        assertAnnotated(type.getTypeArguments().getOnly(), false);
        assertThat(type.getOwnerType().getSort(), is(TypeDefinition.Sort.NON_GENERIC));
        assertAnnotated(type.getOwnerType(), true);
    }

    @Test
    public void testNonGenericOwnersOfGenericInnerClassOfInnerClass() throws Exception {
        TypeDescription.Generic type = describe(Intermediate.Deep.class,
                "L" + OUTER + "$Intermediate$Deep<Ljava/lang/String;>;",
                ".");
        assertAnnotated(type, false);
        assertAnnotated(type.getOwnerType(), true);
        assertAnnotated(type.getOwnerType().getOwnerType(), false);
    }

    @Test
    public void testNonGenericOwnerOfGenericInnerClassAsTypeArgument() throws Exception {
        TypeDescription.Generic type = describe(Inner.class,
                "L" + OUTER + "$Inner<L" + OUTER + "$Inner<Ljava/lang/String;>;>;",
                ".0;");
        assertAnnotated(type, false);
        assertAnnotated(type.getOwnerType(), false);
        assertAnnotated(type.getTypeArguments().getOnly(), false);
        assertAnnotated(type.getTypeArguments().getOnly().getOwnerType(), true);
    }

    @Test
    public void testOwnerOfGenericStaticNestedClassIsNotAnnotated() throws Exception {
        TypeDescription.Generic type = describe(Nested.class, "L" + OUTER + "$Nested<Ljava/lang/String;>;", "");
        assertAnnotated(type, true);
        assertAnnotated(type.getOwnerType(), false);
    }

    @Test
    public void testOwnerOfNonGenericStaticNestedClassIsNotAnnotated() throws Exception {
        TypeDescription.Generic type = describe(StaticPlain.class, null, "");
        assertThat(type.getSort(), is(TypeDefinition.Sort.NON_GENERIC));
        assertAnnotated(type, true);
        assertAnnotated(type.getOwnerType(), false);
    }

    @Test
    public void testStaticOwnerOfGenericInnerClass() throws Exception {
        TypeDescription.Generic type = describe(StaticPlain.Deep.class,
                "L" + OUTER + "$StaticPlain$Deep<Ljava/lang/String;>;",
                "");
        assertAnnotated(type, false);
        assertAnnotated(type.getOwnerType(), true);
        assertAnnotated(type.getOwnerType().getOwnerType(), false);
    }

    @Test
    public void testUnresolvableTypeRetainsAnnotations() throws Exception {
        TypeDescription.Generic type = describe("Lnet/bytebuddy/test/Missing;", "Lnet/bytebuddy/test/Missing<Ljava/lang/String;>;", "");
        assertAnnotated(type, true);
    }

    @Test
    public void testNonGenericInnerClassWithNonGenericOwner() throws Exception {
        TypeDescription.Generic type = describe(Intermediate.class, "L" + OUTER + ".Intermediate;", ".");
        assertThat(type.getSort(), is(TypeDefinition.Sort.NON_GENERIC));
        assertThat(type.asErasure().represents(Intermediate.class), is(true));
        assertAnnotated(type, true);
    }

    @Test
    public void testNonGenericInnerClassWithMultipleNonGenericOwners() throws Exception {
        TypeDescription.Generic type = describe(Intermediate.Plain.class, "L" + OUTER + ".Intermediate.Plain;", "..");
        assertThat(type.getSort(), is(TypeDefinition.Sort.NON_GENERIC));
        assertThat(type.asErasure().represents(Intermediate.Plain.class), is(true));
        assertAnnotated(type, true);
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface SampleAnnotation {
        /* empty */
    }

    @SuppressWarnings("unused")
    public class Inner<T> {

        public class Leaf<S> {
            /* empty */
        }
    }

    public class Intermediate {

        @SuppressWarnings("unused")
        public class Deep<T> {
            /* empty */
        }

        public class Plain {
            /* empty */
        }
    }

    public static class StaticPlain {

        @SuppressWarnings("unused")
        public class Deep<T> {
            /* empty */
        }
    }

    @SuppressWarnings("unused")
    public static class Nested<T> {

        public class Leaf {
            /* empty */
        }
    }
}
