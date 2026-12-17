/*
 * Copyright 2014 - Present Rafael Winterhalter
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package net.bytebuddy.fuzz;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.ClassFileVersion;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.annotation.AnnotationDescription;
import net.bytebuddy.description.modifier.FieldManifestation;
import net.bytebuddy.description.modifier.ModifierContributor;
import net.bytebuddy.description.modifier.Ownership;
import net.bytebuddy.description.modifier.Visibility;
import net.bytebuddy.description.type.TypeDefinition;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.dynamic.loading.ClassLoadingStrategy;
import net.bytebuddy.implementation.DefaultMethodCall;
import net.bytebuddy.implementation.EqualsMethod;
import net.bytebuddy.implementation.ExceptionMethod;
import net.bytebuddy.implementation.FieldAccessor;
import net.bytebuddy.implementation.FixedValue;
import net.bytebuddy.implementation.HashCodeMethod;
import net.bytebuddy.implementation.Implementation;
import net.bytebuddy.implementation.InvocationHandlerAdapter;
import net.bytebuddy.implementation.MethodCall;
import net.bytebuddy.implementation.MethodDelegation;
import net.bytebuddy.implementation.StubMethod;
import net.bytebuddy.implementation.SuperMethodCall;
import net.bytebuddy.implementation.ToStringMethod;
import net.bytebuddy.implementation.bind.annotation.AllArguments;
import net.bytebuddy.implementation.bind.annotation.Argument;
import net.bytebuddy.implementation.bind.annotation.Origin;
import net.bytebuddy.implementation.bind.annotation.RuntimeType;
import net.bytebuddy.implementation.bind.annotation.SuperCall;
import net.bytebuddy.implementation.bind.annotation.This;

import java.io.Serializable;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;

import static net.bytebuddy.matcher.ElementMatchers.isAbstract;
import static net.bytebuddy.matcher.ElementMatchers.isConstructor;
import static net.bytebuddy.matcher.ElementMatchers.isDefaultMethod;
import static net.bytebuddy.matcher.ElementMatchers.isEquals;
import static net.bytebuddy.matcher.ElementMatchers.isHashCode;
import static net.bytebuddy.matcher.ElementMatchers.isToString;
import static net.bytebuddy.matcher.ElementMatchers.named;

/**
 * <p>
 * A coverage-guided fuzzing harness that drives Byte Buddy's class generation pipeline into many shapes, <i>loads</i>
 * and initializes the result, and then uses it. The JVM is the oracle: Byte Buddy either rejects a request with an
 * {@link IllegalArgumentException} or an {@link IllegalStateException}, or the class it creates must be valid. A defect
 * shows as one of the following:
 * </p>
 * <ul>
 * <li>a {@link VerifyError} or {@link ClassFormatError} when the class is loaded and linked,</li>
 * <li>a {@link java.lang.reflect.GenericSignatureFormatError}, {@link java.lang.reflect.MalformedParameterizedTypeException},
 * {@link java.lang.annotation.AnnotationFormatError} or a similar error when reflection reads the generic signatures,
 * annotations or parameter names that Byte Buddy wrote,</li>
 * <li>a {@link LinkageError}, such as an {@link AbstractMethodError} or an {@link IllegalAccessError}, or any other
 * {@link Error} when a generated constructor or method is invoked, or</li>
 * <li>any other exception that escapes Byte Buddy while it creates the class.</li>
 * </ul>
 * <p>
 * Exceptions that the generated code throws by design, for example from {@link ExceptionMethod} or because an argument
 * is {@code null}, are not defects. The harness avoids implementations that recurse, so that a {@link StackOverflowError}
 * always indicates a defect.
 * </p>
 * <p>
 * The harness can be run by the standalone Jazzer driver via {@code --target_class} or replayed as a regression test
 * through the Jazzer JUnit integration; see {@code FuzzRegressionTest}.
 * </p>
 */
public final class ClassGenerationFuzzer {

    /**
     * The maximum number of fields that are defined.
     */
    private static final int MAXIMUM_FIELDS = 4;

    /**
     * The maximum number of methods that are defined.
     */
    private static final int MAXIMUM_METHODS = 6;

    /**
     * The maximum number of constructors that are defined.
     */
    private static final int MAXIMUM_CONSTRUCTORS = 2;

    /**
     * The maximum number of parameters of a defined method or constructor.
     */
    private static final int MAXIMUM_PARAMETERS = 3;

    /**
     * The name of the type variable that the generated type might declare.
     */
    private static final String TYPE_VARIABLE = "T";

    /**
     * The super classes that the generated class might extend. Each declares an accessible constructor without
     * parameters, and none of their methods loops over values that the generated code returns, such as
     * {@code AbstractList#toString} does over the size that a generated {@code size} method returns.
     */
    private static final TypeDefinition[] SUPER_CLASSES = {
            TypeDescription.ForLoadedType.of(Object.class),
            TypeDescription.ForLoadedType.of(Exception.class),
            TypeDescription.ForLoadedType.of(Number.class),
            TypeDescription.ForLoadedType.of(Template.class),
            // A generic super class makes Byte Buddy generate bridge methods for the overridden methods.
            TypeDescription.Generic.Builder.parameterizedType(Template.class, String.class).build()
    };

    /**
     * The interfaces that the generated type might implement, including some that declare default methods.
     */
    private static final Class<?>[] INTERFACES = {Runnable.class, Callable.class, Comparable.class, Serializable.class, Iterable.class, Comparator.class};

    /**
     * A constructor that should not be invoked as this class only defines a static fuzzing entry point.
     */
    private ClassGenerationFuzzer() {
        throw new UnsupportedOperationException("This class is not supposed to be instantiated");
    }

    /**
     * The libFuzzer-style entry point that is invoked once per generated input.
     *
     * @param data A provider for pseudo-random, coverage-guided input values.
     * @throws Throwable If the generated class is invalid, which indicates a defect.
     */
    public static void fuzzerTestOneInput(FuzzedDataProvider data) throws Throwable {
        ClassFileVersion classFileVersion;
        try {
            classFileVersion = ClassFileVersion.ofJavaVersion(data.consumeInt(5, ClassFileVersion.ofThisVm().getJavaVersion()));
        } catch (IllegalArgumentException ignored) {
            return; // An unsupported class file version is a legitimate, well-defined rejection.
        }
        Class<?> type;
        try {
            // The generated class is loaded into the running JVM, so it must not target a newer version than this VM.
            DynamicType.Unloaded<?> unloaded = define(new ByteBuddy(classFileVersion), data).make(); // The generation step.
            type = unloaded.load(ClassGenerationFuzzer.class.getClassLoader(), ClassLoadingStrategy.Default.WRAPPER).getLoaded();
        } catch (IllegalArgumentException ignored) {
            return; // Byte Buddy rejecting an invalid request is correct behavior, not a defect.
        } catch (IllegalStateException ignored) {
            return; // An illegal combination of definition and implementation is rejected during creation.
        }
        // Initializing the type links it, which triggers the JVM's byte code verifier.
        Class.forName(type.getName(), true, type.getClassLoader());
        inspect(type);
        exercise(type, data);
    }

    /**
     * Defines a type with a random shape.
     *
     * @param byteBuddy The Byte Buddy instance to use.
     * @param data      A provider for pseudo-random, coverage-guided input values.
     * @return A builder for the defined type.
     */
    private static DynamicType.Builder<?> define(ByteBuddy byteBuddy, FuzzedDataProvider data) {
        boolean isInterface = data.consumeInt(0, 4) == 0;
        DynamicType.Builder<?> builder = isInterface
                ? byteBuddy.makeInterface()
                : byteBuddy.subclass(data.pickValue(SUPER_CLASSES));
        int interfaces = data.consumeInt(0, 2);
        for (int index = 0; index < interfaces; index++) {
            builder = builder.implement(data.pickValue(INTERFACES));
        }
        builder = builder.name("net.bytebuddy.fuzz.Generated$" + Integer.toHexString(data.consumeInt()));
        boolean typeVariable = data.consumeBoolean();
        if (typeVariable) {
            builder = builder.typeVariable(TYPE_VARIABLE, data.consumeBoolean() ? Object.class : Number.class);
        }
        if (data.consumeBoolean()) {
            builder = builder.annotateType(marker(data));
        }
        int fields = data.consumeInt(0, MAXIMUM_FIELDS);
        for (int index = 0; index < fields; index++) {
            builder = defineField(builder, index, typeVariable, data);
        }
        int constructors = isInterface ? 0 : data.consumeInt(0, MAXIMUM_CONSTRUCTORS);
        for (int index = 0; index < constructors; index++) {
            builder = defineConstructor(builder, fields, typeVariable, data);
        }
        int methods = data.consumeInt(0, MAXIMUM_METHODS);
        for (int index = 0; index < methods; index++) {
            builder = defineMethod(builder, index, fields, typeVariable, isInterface, data);
        }
        return override(builder, fields, isInterface, data);
    }

    /**
     * Defines a field.
     *
     * @param builder      The builder to use.
     * @param index        The index of the field, which determines its name.
     * @param typeVariable {@code true} if the defined type declares a type variable.
     * @param data         A provider for pseudo-random, coverage-guided input values.
     * @param <T>          The loaded type of the built type.
     * @return The builder with the field defined.
     */
    private static <T> DynamicType.Builder<T> defineField(DynamicType.Builder<T> builder, int index, boolean typeVariable, FuzzedDataProvider data) {
        List<ModifierContributor.ForField> modifiers = new ArrayList<ModifierContributor.ForField>();
        modifiers.add(visibility(data));
        if (data.consumeBoolean()) {
            modifiers.add(Ownership.STATIC);
        }
        switch (data.consumeInt(0, 2)) {
            case 0:
                modifiers.add(FieldManifestation.FINAL);
                break;
            case 1:
                modifiers.add(FieldManifestation.VOLATILE);
                break;
            default:
                break;
        }
        DynamicType.Builder.FieldDefinition.Optional.Valuable<T> field = builder.defineField("field" + index, type(data, false, typeVariable), modifiers);
        if (data.consumeInt(0, 3) == 0) {
            // A constant value is only legal for static fields of a matching type, otherwise Byte Buddy rejects it.
            return field.value(data.consumeInt());
        }
        return data.consumeBoolean()
                ? field.annotateField(marker(data))
                : field;
    }

    /**
     * Defines a constructor. A constructor must invoke a super constructor, which Byte Buddy does not validate. Every
     * implementation that is chosen here does so first.
     *
     * @param builder      The builder to use.
     * @param fields       The number of fields that are defined.
     * @param typeVariable {@code true} if the defined type declares a type variable.
     * @param data         A provider for pseudo-random, coverage-guided input values.
     * @param <T>          The loaded type of the built type.
     * @return The builder with the constructor defined.
     */
    private static <T> DynamicType.Builder<T> defineConstructor(DynamicType.Builder<T> builder, int fields, boolean typeVariable, FuzzedDataProvider data) {
        DynamicType.Builder.MethodDefinition.ExceptionDefinition<T> constructor = parameters(builder.defineConstructor(visibility(data)), typeVariable, data);
        Implementation implementation;
        if (data.consumeBoolean()) {
            implementation = SuperMethodCall.INSTANCE;
        } else {
            MethodCall superConstructor = MethodCall.invoke(isConstructor().and(net.bytebuddy.matcher.ElementMatchers.takesArguments(0))).onSuper();
            switch (data.consumeInt(0, 2)) {
                case 0:
                    implementation = superConstructor;
                    break;
                case 1:
                    implementation = superConstructor.andThen(FieldAccessor.ofField("field" + data.consumeInt(0, Math.max(0, fields - 1))).setsArgumentAt(data.consumeInt(0, MAXIMUM_PARAMETERS - 1)));
                    break;
                default:
                    implementation = superConstructor.andThen(MethodDelegation.to(DelegationTarget.class));
                    break;
            }
        }
        DynamicType.Builder.MethodDefinition.ReceiverTypeDefinition<T> defined = constructor.intercept(implementation);
        return data.consumeBoolean()
                ? defined.annotateMethod(marker(data))
                : defined;
    }

    /**
     * Defines a method.
     *
     * @param builder      The builder to use.
     * @param index        The index of the method, which determines its name.
     * @param fields       The number of fields that are defined.
     * @param typeVariable {@code true} if the defined type declares a type variable.
     * @param isInterface  {@code true} if the defined type is an interface.
     * @param data         A provider for pseudo-random, coverage-guided input values.
     * @param <T>          The loaded type of the built type.
     * @return The builder with the method defined.
     */
    private static <T> DynamicType.Builder<T> defineMethod(DynamicType.Builder<T> builder,
                                                           int index,
                                                           int fields,
                                                           boolean typeVariable,
                                                           boolean isInterface,
                                                           FuzzedDataProvider data) {
        List<ModifierContributor.ForMethod> modifiers = new ArrayList<ModifierContributor.ForMethod>();
        modifiers.add(isInterface && data.consumeBoolean() ? Visibility.PUBLIC : visibility(data));
        boolean isStatic = data.consumeBoolean();
        if (isStatic) {
            modifiers.add(Ownership.STATIC);
        }
        DynamicType.Builder.MethodDefinition.ExceptionDefinition<T> method = parameters(builder.defineMethod("method" + index,
                type(data, true, typeVariable),
                modifiers), typeVariable, data);
        if (data.consumeBoolean()) {
            method = method.throwing(data.consumeBoolean() ? Exception.class : IllegalStateException.class);
        }
        DynamicType.Builder.MethodDefinition.ReceiverTypeDefinition<T> intercepted = isInterface && !isStatic && data.consumeBoolean()
                ? method.withoutCode()
                : method.intercept(implementation(fields, data));
        DynamicType.Builder<T> defined = data.consumeBoolean()
                ? intercepted.annotateMethod(marker(data))
                : intercepted;
        if (data.consumeInt(0, 3) == 0) {
            return defined.visit(Advice.to(data.consumeBoolean() ? TimingAdvice.class : ReturnAdvice.class).on(named("method" + index)));
        }
        return defined;
    }

    /**
     * Adds parameters to a method or constructor definition.
     *
     * @param definition   The method or constructor definition.
     * @param typeVariable {@code true} if the defined type declares a type variable.
     * @param data         A provider for pseudo-random, coverage-guided input values.
     * @param <T>          The loaded type of the built type.
     * @return The definition with its parameters defined.
     */
    private static <T> DynamicType.Builder.MethodDefinition.ExceptionDefinition<T> parameters(DynamicType.Builder.MethodDefinition.ParameterDefinition.Initial<T> definition,
                                                                                             boolean typeVariable,
                                                                                             FuzzedDataProvider data) {
        int parameters = data.consumeInt(0, MAXIMUM_PARAMETERS);
        if (data.consumeBoolean()) {
            TypeDefinition[] type = new TypeDefinition[parameters];
            for (int index = 0; index < parameters; index++) {
                type[index] = type(data, false, typeVariable);
            }
            return definition.withParameters(type);
        }
        // Named parameters are written to the MethodParameters attribute, which reflection reads.
        DynamicType.Builder.MethodDefinition.ParameterDefinition<T> named = definition;
        for (int index = 0; index < parameters; index++) {
            DynamicType.Builder.MethodDefinition.ParameterDefinition.Annotatable<T> parameter = named.withParameter(type(data, false, typeVariable),
                    "argument" + index,
                    data.consumeBoolean() ? Modifier.FINAL : 0);
            named = data.consumeBoolean()
                    ? parameter.annotateParameter(marker(data))
                    : parameter;
        }
        return named;
    }

    /**
     * Overrides methods that the generated type inherits.
     *
     * @param builder     The builder to use.
     * @param fields      The number of fields that are defined.
     * @param isInterface {@code true} if the defined type is an interface.
     * @param data        A provider for pseudo-random, coverage-guided input values.
     * @param <T>         The loaded type of the built type.
     * @return The builder with the overridden methods.
     */
    private static <T> DynamicType.Builder<T> override(DynamicType.Builder<T> builder, int fields, boolean isInterface, FuzzedDataProvider data) {
        if (!isInterface && data.consumeBoolean()) {
            builder = builder.method(isToString()).intercept(data.consumeBoolean()
                    ? ToStringMethod.prefixedBy(data.consumeString(8))
                    : implementation(fields, data));
        }
        if (!isInterface && data.consumeBoolean()) {
            builder = builder.method(isEquals()).intercept(data.consumeBoolean()
                    ? EqualsMethod.isolated()
                    : EqualsMethod.requiringSuperClassEquality());
            builder = builder.method(isHashCode()).intercept(data.consumeBoolean()
                    ? HashCodeMethod.usingDefaultOffset()
                    : HashCodeMethod.usingSuperClassOffset());
        }
        if (!isInterface || data.consumeBoolean()) {
            // Implements the abstract methods of the super class and interfaces. Byte Buddy, like the JVM, permits a class
            // that leaves an abstract method unimplemented, but invoking it, for example from an inherited method such as
            // AbstractList#hashCode, fails with an AbstractMethodError that does not indicate a defect.
            builder = builder.method(isAbstract()).intercept(data.consumeBoolean()
                    ? ExceptionMethod.throwing(UnsupportedOperationException.class)
                    : implementation(fields, data));
        }
        if (data.consumeBoolean()) {
            builder = builder.method(isDefaultMethod()).intercept(data.consumeBoolean()
                    ? DefaultMethodCall.unambiguousOnly()
                    : SuperMethodCall.INSTANCE);
        }
        return builder;
    }

    /**
     * Chooses an implementation. Some of the choices are illegal for some methods, which Byte Buddy must reject.
     *
     * @param fields The number of fields that are defined.
     * @param data   A provider for pseudo-random, coverage-guided input values.
     * @return An implementation of a method.
     */
    private static Implementation implementation(int fields, FuzzedDataProvider data) {
        switch (data.consumeInt(0, 14)) {
            case 0:
                return StubMethod.INSTANCE;
            case 1:
                return SuperMethodCall.INSTANCE;
            case 2:
                return FixedValue.nullValue();
            case 3:
                return FixedValue.value(constant(data));
            case 4:
                return FixedValue.argument(data.consumeInt(0, MAXIMUM_PARAMETERS - 1));
            case 5:
                return FixedValue.self();
            case 6:
                return FixedValue.originType();
            case 7:
                return FieldAccessor.ofField("field" + data.consumeInt(0, Math.max(0, fields - 1)));
            case 8:
                return FieldAccessor.ofBeanProperty();
            case 9:
                return ExceptionMethod.throwing(IllegalStateException.class, data.consumeString(8));
            case 10:
                return MethodDelegation.to(DelegationTarget.class);
            case 11:
                return InvocationHandlerAdapter.of(NullInvocationHandler.INSTANCE);
            case 12:
                return MethodCall.invoke(DelegationTarget.DESCRIBE).with(data.consumeString(8));
            case 13:
                return Advice.to(data.consumeBoolean() ? TimingAdvice.class : ReturnAdvice.class).wrap(StubMethod.INSTANCE);
            default:
                return DefaultMethodCall.unambiguousOnly();
        }
    }

    /**
     * Chooses a constant value, including values that are not constants in the class file and that Byte Buddy stores
     * in a static field of the generated type.
     *
     * @param data A provider for pseudo-random, coverage-guided input values.
     * @return A value to return from a method.
     */
    private static Object constant(FuzzedDataProvider data) {
        switch (data.consumeInt(0, 8)) {
            case 0:
                return data.consumeInt();
            case 1:
                return data.consumeLong();
            case 2:
                return data.consumeBoolean();
            case 3:
                return data.consumeDouble();
            case 4:
                return data.consumeString(16);
            case 5:
                return String.class;
            case 6:
                return ElementType.FIELD;
            case 7:
                return (byte) data.consumeInt();
            default:
                return new ArrayList<Object>();
        }
    }

    /**
     * Chooses a type, including generic types and type annotations, which Byte Buddy writes to generic signatures and
     * type annotation attributes.
     *
     * @param data         A provider for pseudo-random, coverage-guided input values.
     * @param allowVoid    {@code true} if {@code void} is a legal choice.
     * @param typeVariable {@code true} if the defined type declares a type variable.
     * @return A type definition.
     */
    private static TypeDefinition type(FuzzedDataProvider data, boolean allowVoid, boolean typeVariable) {
        switch (data.consumeInt(0, 12)) {
            case 0:
                return TypeDescription.ForLoadedType.of(allowVoid ? void.class : char.class);
            case 1:
                return TypeDescription.ForLoadedType.of(int.class);
            case 2:
                return TypeDescription.ForLoadedType.of(long.class);
            case 3:
                return TypeDescription.ForLoadedType.of(boolean.class);
            case 4:
                return TypeDescription.ForLoadedType.of(double.class);
            case 5:
                return TypeDescription.ForLoadedType.of(Object.class);
            case 6:
                return TypeDescription.ForLoadedType.of(String.class);
            case 7:
                return TypeDescription.ForLoadedType.of(int[].class);
            case 8:
                return TypeDescription.Generic.Builder.parameterizedType(List.class, String.class).build();
            case 9:
                return TypeDescription.Generic.Builder.parameterizedType(TypeDescription.ForLoadedType.of(List.class),
                        TypeDescription.Generic.Builder.rawType(Number.class).asWildcardUpperBound()).build();
            case 10:
                // A type variable that is not declared must be rejected by Byte Buddy's validation.
                return typeVariable || data.consumeBoolean()
                        ? TypeDescription.Generic.Builder.typeVariable(TYPE_VARIABLE).build()
                        : TypeDescription.ForLoadedType.of(Number.class);
            case 11:
                return TypeDescription.Generic.Builder.rawType(String.class).build(AnnotationDescription.Builder.ofType(TypeMarker.class)
                        .define("value", data.consumeInt())
                        .build());
            default:
                return TypeDescription.Generic.Builder.rawType(String.class).asArray(data.consumeInt(1, 3)).build();
        }
    }

    /**
     * Chooses a visibility.
     *
     * @param data A provider for pseudo-random, coverage-guided input values.
     * @return A visibility.
     */
    private static Visibility visibility(FuzzedDataProvider data) {
        switch (data.consumeInt(0, 3)) {
            case 0:
                return Visibility.PUBLIC;
            case 1:
                return Visibility.PROTECTED;
            case 2:
                return Visibility.PACKAGE_PRIVATE;
            default:
                return Visibility.PRIVATE;
        }
    }

    /**
     * Creates an annotation with random property values, which reflection reads back.
     *
     * @param data A provider for pseudo-random, coverage-guided input values.
     * @return A description of a {@link Marker} annotation.
     */
    private static AnnotationDescription marker(FuzzedDataProvider data) {
        AnnotationDescription.Builder builder = AnnotationDescription.Builder.ofType(Marker.class);
        if (data.consumeBoolean()) {
            builder = builder.define("value", data.consumeString(16));
        }
        if (data.consumeBoolean()) {
            int[] numbers = new int[data.consumeInt(0, 4)];
            for (int index = 0; index < numbers.length; index++) {
                numbers[index] = data.consumeInt();
            }
            builder = builder.defineArray("numbers", numbers);
        }
        if (data.consumeBoolean()) {
            builder = builder.define("type", data.pickValue(INTERFACES));
        }
        if (data.consumeBoolean()) {
            builder = builder.define("kind", data.pickValue(ElementType.values()));
        }
        return builder.build();
    }

    /**
     * Reads the generic signatures, annotations and parameter names of the generated type through reflection, which
     * fails if Byte Buddy wrote a malformed attribute.
     *
     * @param type The generated type.
     */
    private static void inspect(Class<?> type) {
        type.getTypeParameters();
        type.getGenericSuperclass();
        type.getGenericInterfaces();
        type.getAnnotations();
        for (Field field : type.getDeclaredFields()) {
            field.getGenericType();
            field.getAnnotations();
            field.getAnnotatedType().getAnnotations();
        }
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            constructor.getGenericParameterTypes();
            constructor.getGenericExceptionTypes();
            constructor.getAnnotations();
            constructor.getParameterAnnotations();
            constructor.getParameters();
        }
        for (Method method : type.getDeclaredMethods()) {
            method.getGenericReturnType();
            method.getGenericParameterTypes();
            method.getGenericExceptionTypes();
            method.getAnnotations();
            method.getParameterAnnotations();
            method.getParameters();
            method.getAnnotatedReturnType().getAnnotations();
        }
    }

    /**
     * Instantiates the generated type and invokes its methods with arguments of the right type.
     *
     * @param type The generated type.
     * @param data A provider for pseudo-random, coverage-guided input values.
     * @throws Throwable If the generated code fails with an error, which indicates a defect.
     */
    private static void exercise(Class<?> type, FuzzedDataProvider data) throws Throwable {
        Object instance = null;
        if (!type.isInterface() && !Modifier.isAbstract(type.getModifiers())) {
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                Object created = invoke(constructor, null, arguments(constructor.getParameterTypes(), data));
                if (instance == null) {
                    instance = created;
                }
            }
        }
        for (Method method : type.getDeclaredMethods()) {
            if (Modifier.isAbstract(method.getModifiers()) || !Modifier.isStatic(method.getModifiers()) && instance == null) {
                continue;
            }
            invoke(method, instance, arguments(method.getParameterTypes(), data));
        }
    }

    /**
     * Creates arguments for the given parameter types.
     *
     * @param parameterType The parameter types.
     * @param data          A provider for pseudo-random, coverage-guided input values.
     * @return An array of arguments.
     */
    private static Object[] arguments(Class<?>[] parameterType, FuzzedDataProvider data) {
        Object[] argument = new Object[parameterType.length];
        for (int index = 0; index < parameterType.length; index++) {
            Class<?> type = parameterType[index];
            if (type == int.class) {
                argument[index] = data.consumeInt();
            } else if (type == long.class) {
                argument[index] = data.consumeLong();
            } else if (type == boolean.class) {
                argument[index] = data.consumeBoolean();
            } else if (type == double.class) {
                argument[index] = data.consumeDouble();
            } else if (type == char.class) {
                argument[index] = data.consumeChar();
            } else if (type.isArray()) {
                argument[index] = data.consumeBoolean() ? null : Array.newInstance(type.getComponentType(), data.consumeInt(0, 2));
            } else if (type == String.class || type == Object.class) {
                argument[index] = data.consumeBoolean() ? null : data.consumeString(8);
            } else if (type == List.class) {
                argument[index] = data.consumeBoolean() ? null : new ArrayList<Object>();
            } else {
                argument[index] = null;
            }
        }
        return argument;
    }

    /**
     * Invokes a constructor or method. An exception that the generated code throws is expected, an error is not.
     *
     * @param target   The constructor or method to invoke.
     * @param instance The instance to invoke a method on, or {@code null}.
     * @param argument The arguments of the invocation.
     * @return The created instance for a constructor, or {@code null}.
     * @throws Throwable If the invocation fails with an error, which indicates a defect.
     */
    private static Object invoke(AccessibleObject target, Object instance, Object[] argument) throws Throwable {
        target.setAccessible(true);
        try {
            if (target instanceof Constructor<?>) {
                return ((Constructor<?>) target).newInstance(argument);
            }
            ((Method) target).invoke(instance, argument);
            return null;
        } catch (InvocationTargetException exception) {
            if (exception.getCause() instanceof Error) {
                throw exception.getCause();
            }
            return null;
        }
    }

    /**
     * A generic super class with abstract methods of different shapes.
     *
     * @param <T> The type of the values that this class processes.
     */
    public abstract static class Template<T> {

        /**
         * Returns a value.
         *
         * @return A value.
         */
        public abstract T value();

        /**
         * Computes a value.
         *
         * @param value A value.
         * @param other Another value.
         * @return The computed value.
         */
        protected abstract int compute(int value, long other);

        /**
         * Accepts a value.
         *
         * @param value The value.
         */
        public abstract void accept(T value);

        /**
         * Returns the given value.
         *
         * @param value The value.
         * @return The given value.
         */
        public T identity(T value) {
            return value;
        }
    }

    /**
     * An annotation that the generated type, its members and its parameters might be annotated with.
     */
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Marker {

        /**
         * A string value.
         *
         * @return A string value.
         */
        String value() default "";

        /**
         * An array value.
         *
         * @return An array value.
         */
        int[] numbers() default {};

        /**
         * A type value.
         *
         * @return A type value.
         */
        Class<?> type() default Object.class;

        /**
         * An enumeration value.
         *
         * @return An enumeration value.
         */
        ElementType kind() default ElementType.TYPE;
    }

    /**
     * A type annotation that generic types might be annotated with.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE_USE)
    public @interface TypeMarker {

        /**
         * A numeric value.
         *
         * @return A numeric value.
         */
        int value();
    }

    /**
     * A target for {@link MethodDelegation} and {@link MethodCall}. None of its methods invokes the generated code
     * again, other than through a super method call, so that an invocation cannot recurse.
     */
    public static class DelegationTarget {

        /**
         * The {@link #describe(String)} method.
         */
        protected static final Method DESCRIBE;

        /*
         * Resolves the described method.
         */
        static {
            try {
                DESCRIBE = DelegationTarget.class.getMethod("describe", String.class);
            } catch (NoSuchMethodException exception) {
                throw new IllegalStateException(exception);
            }
        }

        /**
         * Describes a value.
         *
         * @param value The value to describe.
         * @return A description of the value.
         */
        public static String describe(String value) {
            return "described:" + value;
        }

        /**
         * Intercepts a method by invoking its super method.
         *
         * @param zuper A callable for the super method.
         * @return The return value of the super method.
         * @throws Exception If the super method throws an exception.
         */
        @RuntimeType
        public static Object superCall(@SuperCall Callable<?> zuper) throws Exception {
            return zuper.call();
        }

        /**
         * Intercepts a method that takes a first argument of type {@code int}.
         *
         * @param value The first argument.
         * @return The negated value.
         */
        public static int negate(@Argument(0) int value) {
            return -value;
        }

        /**
         * Intercepts any method.
         *
         * @param self      The instance on which the method is invoked.
         * @param origin    A description of the intercepted method.
         * @param arguments All arguments of the intercepted method.
         * @return A description of the invocation.
         */
        public static String intercept(@This Object self, @Origin String origin, @AllArguments Object[] arguments) {
            return origin + arguments.length;
        }
    }

    /**
     * An advice that measures the duration of a method and observes its exceptions.
     */
    public static class TimingAdvice {

        /**
         * Invoked when entering a method.
         *
         * @param arguments The arguments of the method.
         * @return The time of entering the method.
         */
        @Advice.OnMethodEnter
        public static long enter(@Advice.AllArguments Object[] arguments) {
            return System.nanoTime() + arguments.length;
        }

        /**
         * Invoked when exiting a method.
         *
         * @param started The time of entering the method.
         * @param thrown  The exception the method threw, or {@code null}.
         */
        @Advice.OnMethodExit(onThrowable = Throwable.class)
        public static void exit(@Advice.Enter long started, @Advice.Thrown Throwable thrown) {
            if (thrown == null && started == 0L) {
                throw new IllegalStateException();
            }
        }
    }

    /**
     * An advice that observes the return value of a method.
     */
    public static class ReturnAdvice {

        /**
         * Invoked when exiting a method.
         *
         * @param origin   A description of the method.
         * @param returned The value that the method returns.
         */
        @Advice.OnMethodExit
        public static void exit(@Advice.Origin String origin, @Advice.Return(typing = net.bytebuddy.implementation.bytecode.assign.Assigner.Typing.DYNAMIC) Object returned) {
            if (origin == null) {
                throw new IllegalStateException(String.valueOf(returned));
            }
        }
    }

    /**
     * An invocation handler that returns {@code null}.
     */
    public enum NullInvocationHandler implements InvocationHandler {

        /**
         * The singleton instance.
         */
        INSTANCE;

        /**
         * {@inheritDoc}
         */
        public Object invoke(Object proxy, Method method, Object[] arguments) {
            return null;
        }
    }
}
