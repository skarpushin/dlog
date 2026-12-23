package org.dlog.client.code.aop;

import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.type.AnnotationMetadata;

/**
 * Registers a {@link DLogTraceBeanPostProcessor} as a bean with the settings that {@link
 * EnableDLogAopBasedMethodsLogging} carries. The enable annotation imports this registrar.
 */
class DLogAopBasedMethodsLoggingRegistrar implements ImportBeanDefinitionRegistrar {

  /**
   * Is the name of the bean under which this registrar registers the post-processor. The name
   * differs from the one that a registration by hand would give, {@code
   * dLogTraceBeanPostProcessor}, so that the two registrations can coexist.
   *
   * @see DLogTraceBeanPostProcessor#postProcessAfterInitialization(Object, String)
   */
  static final String BEAN_NAME = "org.dlog.client.code.aop.internalDLogTraceBeanPostProcessor";

  @Override
  public void registerBeanDefinitions(
      AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
    if (registry.containsBeanDefinition(BEAN_NAME)) {
      // Enabled on several configuration classes: the first one's settings apply
      return;
    }

    MergedAnnotation<EnableDLogAopBasedMethodsLogging> enable =
        metadata.getAnnotations().get(EnableDLogAopBasedMethodsLogging.class);
    if (!enable.isPresent()) {
      throw new IllegalArgumentException(
          "@EnableDLogAopBasedMethodsLogging is not present on importing class "
              + metadata.getClassName());
    }

    RootBeanDefinition ret = new RootBeanDefinition(DLogTraceBeanPostProcessor.class);
    ret.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);
    ret.getConstructorArgumentValues().addIndexedArgumentValue(0, enable.getInt("order"));
    ret.getConstructorArgumentValues()
        .addIndexedArgumentValue(1, enable.getEnum("loggingMode", DLogExceptionLoggingMode.class));
    registry.registerBeanDefinition(BEAN_NAME, ret);
  }
}
