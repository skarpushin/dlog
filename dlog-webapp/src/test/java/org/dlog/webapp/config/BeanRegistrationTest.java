package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import org.dlog.webapp.DLogWebApp;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ControllerAdvice;

/**
 * The controllers and their advices reach Spring through the annotations on their classes, while
 * every other bean is registered in a configuration class. These tests report a controller which
 * the component scan of the application does not reach, which the application would answer with
 * {@code 404} for its pages, a bean of another kind which is annotated and would be registered
 * twice, and a dependency of a controller which nothing registers, which would fail the start of
 * the application.
 */
class BeanRegistrationTest {
  private static final String APPLICATION_PACKAGE = DLogWebApp.class.getPackageName() + ".";

  @Test
  void everyControllerAndAdviceIsReachedByTheScanOfTheApplication() {
    // Given: the classes which carry the annotation of a controller or of an advice
    // When: they are collected
    Set<String> outside = new TreeSet<>();
    for (String className : classesAnnotatedWith(Controller.class, ControllerAdvice.class)) {
      if (!className.startsWith(APPLICATION_PACKAGE)) {
        outside.add(className);
      }
    }

    // Then: each of them lies in the package the application scans
    assertEquals(Set.of(), outside, "controllers and advices outside the scanned package");
  }

  @Test
  void onlyControllersAndAdvicesAreRegisteredThroughTheirAnnotation() {
    // Given: the classes which carry the annotation of a bean of any kind
    Set<String> controllersAndAdvices =
        classesAnnotatedWith(Controller.class, ControllerAdvice.class);
    Set<String> configurations = classesAnnotatedWith(Configuration.class);

    // When: the controllers, the advices and the configurations are left out
    Set<String> registeredOtherwise = new TreeSet<>();
    for (String className : classesAnnotatedWith(Component.class)) {
      if (!controllersAndAdvices.contains(className) && !configurations.contains(className)) {
        registeredOtherwise.add(className);
      }
    }

    // Then: no class is left, so no bean is registered by the scan and by a configuration class
    assertEquals(
        Set.of(),
        registeredOtherwise,
        "beans registered both by the scan and by a configuration class");
  }

  /** The application class itself is the entry point of the scan and lives above the package. */
  @Test
  void configurationClassesLiveInTheConfigurationPackage() {
    Set<String> outside = new TreeSet<>();
    for (String className : classesAnnotatedWith(Configuration.class)) {
      if (!className.equals(DLogWebApp.class.getName())
          && !className.startsWith(getClass().getPackageName() + ".")) {
        outside.add(className);
      }
    }

    assertEquals(Set.of(), outside, "configuration classes outside the configuration package");
  }

  /**
   * The scan registers the controllers and the advices without looking at what they need, so a
   * dependency which no configuration class provides is reported only when the application starts.
   */
  @Test
  void everyDependencyOfAControllerOrAdviceIsRegisteredByAConfigurationClass()
      throws ClassNotFoundException {
    // Given: the types of the beans which the configuration classes register
    Set<Class<?>> registeredTypes = new HashSet<>();
    for (String className : classesAnnotatedWith(Configuration.class)) {
      for (Class<?> type = loadClass(className); type != null; type = type.getSuperclass()) {
        for (Method method : type.getDeclaredMethods()) {
          if (method.isAnnotationPresent(Bean.class)) {
            registeredTypes.add(method.getReturnType());
          }
        }
      }
    }

    // When: the dependencies of the controllers and the advices are collected
    Set<String> unregistered = new TreeSet<>();
    for (String className : classesAnnotatedWith(Controller.class, ControllerAdvice.class)) {
      for (Constructor<?> constructor : loadClass(className).getConstructors()) {
        for (Class<?> dependency : constructor.getParameterTypes()) {
          // Then: a configuration class registers it
          if (!registeredTypes.contains(dependency)) {
            unregistered.add(className + " needs " + dependency.getName());
          }
        }
      }
    }

    assertEquals(Set.of(), unregistered, "dependencies which nothing registers");
  }

  /** Loads the class without running its static initializers. */
  private static Class<?> loadClass(String className) throws ClassNotFoundException {
    return Class.forName(className, false, BeanRegistrationTest.class.getClassLoader());
  }

  /**
   * Returns the classes of the application which carry one of the given annotations, an annotation
   * which itself carries one of them counts as well, like {@code @RestController} does.
   */
  private static Set<String> classesAnnotatedWith(Class<? extends Annotation>... annotations) {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false);
    for (Class<? extends Annotation> annotation : annotations) {
      scanner.addIncludeFilter(new AnnotationTypeFilter(annotation));
    }

    Set<String> ret = new TreeSet<>();
    for (BeanDefinition candidate : scanner.findCandidateComponents("org.dlog.webapp")) {
      String className = candidate.getBeanClassName();
      if (!isTestClass(className)) {
        ret.add(className);
      }
    }
    return ret;
  }

  /** Tells a class of the test sources from a class of the application by where its file lives. */
  private static boolean isTestClass(String className) {
    URL classFile =
        BeanRegistrationTest.class
            .getClassLoader()
            .getResource(className.replace('.', '/') + ".class");
    return classFile.toString().contains("/test-classes/");
  }
}
