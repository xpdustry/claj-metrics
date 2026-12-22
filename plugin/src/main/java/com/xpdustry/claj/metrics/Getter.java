package com.xpdustry.claj.metrics;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;


/** Reads a path of public fields and methods, like {@code room.clients()}. Handles avoid boxing integers. */
final class Getter {
  final boolean isInteger;
  private final MethodHandle[] parents;
  private final MethodHandle last;

  Getter(Class<?> type, String path) throws ReflectiveOperationException {
    String[] names = path.split("\\.");
    parents = new MethodHandle[names.length - 1];
    for (int i=0; i<parents.length; i++) {
      MethodHandle handle = find(type, names[i]);
      type = handle.type().returnType();
      parents[i] = handle.asType(MethodType.methodType(Object.class, Object.class));
    }
    MethodHandle handle = find(type, names[parents.length]);
    type = handle.type().returnType();
    isInteger = type == int.class || type == long.class || type == short.class || type == byte.class;
    last = handle.asType(MethodType.methodType(isInteger ? long.class : Object.class, Object.class));
  }

  private static MethodHandle find(Class<?> type, String name) throws ReflectiveOperationException {
    boolean isMethod = name.endsWith("()");
    AccessibleObject member = isMethod ? type.getMethod(name.substring(0, name.length() - 2)) : type.getField(name);
    member.setAccessible(true);
    MethodHandles.Lookup lookup = MethodHandles.publicLookup();
    return isMethod ? lookup.unreflect((Method)member) : lookup.unreflectGetter((Field)member);
  }

  /** @return the object holding the value, or {@code null} if a part of the path is. */
  Object parent(Object root) throws Throwable {
    for (int i=0; i<parents.length && root != null; i++) root = (Object)parents[i].invokeExact(root);
    return root;
  }

  Object get(Object parent) throws Throwable {
    return (Object)last.invokeExact(parent);
  }

  /** Only if {@link #isInteger}. */
  long getLong(Object parent) throws Throwable {
    return (long)last.invokeExact(parent);
  }
}
