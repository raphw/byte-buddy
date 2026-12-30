package net.bytebuddy.pool;

import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.ClassFileLocator;
import org.junit.Test;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.TypeReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

public class TypePoolDefaultMalformedDescriptorTest {

    private static final String FOO = "foo";

    private static final String TYPE_NAME = "net.bytebuddy.test.Sample";

    private static final String INTERNAL_NAME = "net/bytebuddy/test/Sample";

    private static final String OBJECT_DESCRIPTOR = "Ljava/lang/Object;";

    private static final String METHOD_DESCRIPTOR = "(Ljava/lang/String;)V";

    private static final String METHOD_ARRAY_DESCRIPTOR = "[" + METHOD_DESCRIPTOR;

    private static TypeDescription describe(byte[] classFile) {
        return TypePool.Default.of(new ClassFileLocator.Compound(
                ClassFileLocator.Simple.of(TYPE_NAME, classFile),
                ClassFileLocator.ForClassLoader.ofSystemLoader())).describe(TYPE_NAME).resolve();
    }

    private static ClassWriter classWriter(int version) {
        ClassWriter classWriter = new ClassWriter(0);
        classWriter.visit(version, Opcodes.ACC_PUBLIC, INTERNAL_NAME, null, "java/lang/Object", null);
        return classWriter;
    }

    private static byte[] ofField(String descriptor) {
        ClassWriter classWriter = classWriter(Opcodes.V1_8);
        classWriter.visitField(Opcodes.ACC_PUBLIC, FOO, descriptor, null, null).visitEnd();
        classWriter.visitEnd();
        return classWriter.toByteArray();
    }

    private static byte[] ofMethod(String descriptor) {
        ClassWriter classWriter = classWriter(Opcodes.V1_8);
        classWriter.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, FOO, descriptor, null, null).visitEnd();
        classWriter.visitEnd();
        return classWriter.toByteArray();
    }

    @Test
    public void testFieldOfFieldTypeIsResolved() throws Exception {
        assertThat(describe(ofField(OBJECT_DESCRIPTOR)).getDeclaredFields().getOnly().getType().asErasure(),
                is(TypeDescription.ForLoadedType.of(Object.class)));
    }

    @Test(expected = IllegalStateException.class)
    public void testFieldOfMethodTypeIsRejected() throws Exception {
        describe(ofField(METHOD_DESCRIPTOR));
    }

    @Test
    public void testMethodOfFieldTypesIsResolved() throws Exception {
        assertThat(describe(ofMethod("(" + OBJECT_DESCRIPTOR + ")V")).getDeclaredMethods().getOnly().getParameters().asTypeList().getStackSize(), is(1));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testMethodParameterOfMethodTypeIsRejected() throws Exception {
        describe(ofMethod("(" + METHOD_DESCRIPTOR + ")V"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testMethodReturnTypeOfMethodTypeIsRejected() throws Exception {
        describe(ofMethod("()" + METHOD_DESCRIPTOR)).getDeclaredMethods().getOnly().getReturnType();
    }

    @Test(expected = IllegalStateException.class)
    public void testRecordComponentOfMethodTypeIsRejected() throws Exception {
        ClassWriter classWriter = classWriter(Opcodes.V16);
        classWriter.visitRecordComponent(FOO, METHOD_DESCRIPTOR, null).visitEnd();
        classWriter.visitEnd();
        describe(classWriter.toByteArray());
    }

    @Test(expected = IllegalStateException.class)
    public void testAnnotationTypeValueOfMethodTypeIsRejected() throws Exception {
        ClassWriter classWriter = classWriter(Opcodes.V1_8);
        AnnotationVisitor annotationVisitor = classWriter.visitAnnotation("Lnet/bytebuddy/test/Annotation;", true);
        annotationVisitor.visit(FOO, Type.getMethodType(METHOD_DESCRIPTOR));
        annotationVisitor.visitEnd();
        classWriter.visitEnd();
        describe(classWriter.toByteArray());
    }

    private static byte[] ofTypeAnnotation(int step) {
        ClassWriter classWriter = classWriter(Opcodes.V1_8);
        classWriter.visitTypeAnnotation(TypeReference.newSuperTypeReference(-1).getValue(),
                TypePath.fromString("*"),
                "Lnet/bytebuddy/test/Annotation;",
                true).visitEnd();
        classWriter.visitEnd();
        byte[] classFile = classWriter.toByteArray();
        // The class file ends with the type annotation: path length, step, argument, type index and number of values.
        int index = classFile.length - 6;
        assertThat(classFile[index - 1], is((byte) 1));
        assertThat(classFile[index], is((byte) TypePath.WILDCARD_BOUND));
        classFile[index] = (byte) step;
        return classFile;
    }

    @Test
    public void testTypeAnnotationOfKnownTypePathIsResolved() throws Exception {
        assertThat(describe(ofTypeAnnotation(TypePath.TYPE_ARGUMENT)).getName(), is(TYPE_NAME));
    }

    @Test(expected = IllegalStateException.class)
    public void testTypeAnnotationOfUnknownTypePathIsRejected() throws Exception {
        describe(ofTypeAnnotation(TypePath.TYPE_ARGUMENT + 1));
    }

    @Test(expected = IllegalStateException.class)
    public void testTypeNameOfMethodArrayTypeIsRejected() throws Exception {
        ClassWriter classWriter = new ClassWriter(0);
        classWriter.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, METHOD_ARRAY_DESCRIPTOR, null, "java/lang/Object", null);
        classWriter.visitEnd();
        describe(classWriter.toByteArray());
    }

    @Test(expected = IllegalStateException.class)
    public void testNestHostOfMethodArrayTypeIsRejected() throws Exception {
        ClassWriter classWriter = classWriter(Opcodes.V11);
        classWriter.visitNestHost(METHOD_ARRAY_DESCRIPTOR);
        classWriter.visitEnd();
        describe(classWriter.toByteArray());
    }

    @Test(expected = IllegalStateException.class)
    public void testNestMemberOfMethodArrayTypeIsRejected() throws Exception {
        ClassWriter classWriter = classWriter(Opcodes.V11);
        classWriter.visitNestMember(METHOD_ARRAY_DESCRIPTOR);
        classWriter.visitEnd();
        describe(classWriter.toByteArray());
    }

    private static byte[] ofAnnotationDefault(String descriptor) {
        ClassWriter classWriter = classWriter(Opcodes.V1_8);
        MethodVisitor methodVisitor = classWriter.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, FOO, descriptor, null, null);
        AnnotationVisitor annotationVisitor = methodVisitor.visitAnnotationDefault();
        annotationVisitor.visitArray(null).visitEnd();
        annotationVisitor.visitEnd();
        methodVisitor.visitEnd();
        classWriter.visitEnd();
        return classWriter.toByteArray();
    }

    @Test
    public void testAnnotationDefaultOfArrayTypeIsResolved() throws Exception {
        assertThat(describe(ofAnnotationDefault("()[Ljava/lang/String;")).getDeclaredMethods().getOnly().getReturnType().asErasure(),
                is(TypeDescription.ForLoadedType.of(String[].class)));
    }

    @Test(expected = IllegalStateException.class)
    public void testAnnotationDefaultOfMethodArrayTypeIsRejected() throws Exception {
        describe(ofAnnotationDefault("()" + METHOD_ARRAY_DESCRIPTOR));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testAnnotationDefaultOfMethodTypeIsRejected() throws Exception {
        describe(ofAnnotationDefault("()" + METHOD_DESCRIPTOR));
    }

    @Test
    public void testArrayOfMaximumArityIsResolved() throws Exception {
        String descriptor = arrayDescriptor(TypeDescription.ArrayProjection.MAXIMUM_ARITY);
        TypeDescription field = describe(ofField(descriptor)).getDeclaredFields().getOnly().getType().asErasure();
        assertThat(field.getName(), is(descriptor));
        assertThat(field.toString(), is("class " + descriptor));
        assertThat(describe(ofMethod("()" + descriptor)).getDeclaredMethods().getOnly().getReturnType().asErasure(), is(field));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testFieldOfArrayAboveMaximumArityIsRejected() throws Exception {
        describe(ofField(arrayDescriptor(TypeDescription.ArrayProjection.MAXIMUM_ARITY + 1))).getDeclaredFields().getOnly().getType().asErasure();
    }

    @Test(expected = IllegalArgumentException.class)
    public void testMethodReturnTypeOfArrayAboveMaximumArityIsRejected() throws Exception {
        describe(ofMethod("()" + arrayDescriptor(TypeDescription.ArrayProjection.MAXIMUM_ARITY + 1)))
                .getDeclaredMethods()
                .getOnly()
                .getReturnType()
                .asErasure();
    }

    @Test(expected = IllegalArgumentException.class)
    public void testMethodParameterTypeOfArrayAboveMaximumArityIsRejected() throws Exception {
        describe(ofMethod("(" + arrayDescriptor(TypeDescription.ArrayProjection.MAXIMUM_ARITY + 1) + ")V"))
                .getDeclaredMethods()
                .getOnly()
                .getParameters()
                .getOnly()
                .getType()
                .asErasure();
    }

    @Test(expected = IllegalArgumentException.class)
    public void testSuperClassOfArrayAboveMaximumArityIsRejected() throws Exception {
        ClassWriter classWriter = new ClassWriter(0);
        classWriter.visit(Opcodes.V1_8,
                Opcodes.ACC_PUBLIC,
                INTERNAL_NAME,
                null,
                arrayDescriptor(TypeDescription.ArrayProjection.MAXIMUM_ARITY + 1),
                null);
        classWriter.visitEnd();
        describe(classWriter.toByteArray()).getSuperClass().asErasure();
    }

    @Test(expected = IllegalArgumentException.class)
    public void testArrayOfExcessiveArityIsRejected() throws Exception {
        describe(ofField(arrayDescriptor(60000))).getDeclaredFields().getOnly().getType().toString();
    }

    private static String arrayDescriptor(int arity) {
        StringBuilder stringBuilder = new StringBuilder();
        for (int index = 0; index < arity; index++) {
            stringBuilder.append('[');
        }
        return stringBuilder.append('I').toString();
    }
}
