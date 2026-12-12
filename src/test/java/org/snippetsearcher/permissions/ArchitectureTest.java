package org.snippetsearcher.permissions;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.List;
import java.util.stream.Stream;
import org.snippetsearcher.permissions.messaging.MessageHandler;
import org.springframework.data.repository.Repository;

/**
 * The rules that keep the service a modular monolith split by domain. Each one says in {@code
 * because} why it exists, so a failing build explains itself. The README ("Arquitectura") lists
 * them too.
 *
 * <p>ArchUnit fails a rule whose {@code that()} matches no class, to catch a typo in a package
 * name. Every rule says {@code allowEmptyShould(false)}, as printscript does.
 */
@AnalyzeClasses(
    packagesOf = Application.class,
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  private static final String ROOT = "org.snippetsearcher.permissions";

  /**
   * Domain features ({@code feature/}): each one is entered by HTTP ({@code api/}), by events
   * ({@code messaging/}), or both. {@code ownership}: learns who owns each snippet from the
   * snippets service's events. {@code sharing}: {@code POST /shares}, with the read-your-writes
   * wait. {@code users}: {@code GET /users}, the search to pick who to share with.
   */
  private static final List<String> FEATURES =
      List.of("feature.ownership", "feature.sharing", "feature.users");

  /**
   * Modules the features build on ({@code core/}). {@code users} is only a port: the users live in
   * Auth0.
   */
  private static final List<String> CORE = List.of("core.sharing", "core.users", "core.shared");

  /**
   * Cross-cutting infrastructure that comes from the template. Adapters to other services or third
   * parties (behind a port in {@code core/}) go here too, each in its own package.
   */
  private static final List<String> INFRASTRUCTURE =
      List.of(
          "infrastructure.auth",
          "infrastructure.observability",
          "infrastructure.http",
          "infrastructure.auth0");

  /**
   * Redis Streams plumbing ({@code messaging/}): the consumer, the dispatcher and the outbox.
   * Features build on it (their handlers implement {@code MessageHandler} and publish with {@code
   * EventPublisher}), so it is not infrastructure they must stay away from.
   */
  private static final String EVENTS = "messaging";

  @ArchTest
  static final ArchRule FEATURES_DO_NOT_DEPEND_ON_EACH_OTHER =
      // One slice per package under feature/, so it covers every feature without listing them.
      slices()
          .matching(ROOT + ".feature.(*)..")
          .should()
          .notDependOnEachOther()
          .allowEmptyShould(false)
          .as("features should not depend on each other")
          .because(
              "each feature can change or be removed without touching the others; what they share"
                  + " goes to core/");

  @ArchTest
  static final ArchRule ONLY_SHARING_TOUCHES_ITS_TABLES =
      noClasses()
          .that()
          .resideOutsideOfPackage(module("core.sharing"))
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName(ROOT + ".core.sharing.SharingStore")
          .because(
              "core/sharing/ owns snippet_owner and snippet_grant: the rules of who can read what"
                  + " live in SharingService, and everyone else goes through it");

  @ArchTest
  static final ArchRule ONLY_THE_ADAPTER_KNOWS_AUTH0 =
      noClasses()
          .that()
          .resideOutsideOfPackage(module("infrastructure.auth0"))
          .should()
          .dependOnClassesThat()
          .resideInAPackage(module("infrastructure.auth0"))
          .because(
              "the user search goes through the UserDirectory port in core/users/: Auth0's"
                  + " Management API, its token and its caches stay in infrastructure/auth0/");

  @ArchTest
  static final ArchRule CONTROLLERS_DO_NOT_USE_REPOSITORIES =
      noClasses()
          .that()
          .haveSimpleNameEndingWith("Controller")
          .should()
          .dependOnClassesThat(
              assignableTo(Repository.class)
                  .or(annotatedWith(org.springframework.stereotype.Repository.class)))
          .allowEmptyShould(false)
          .because(
              "a controller only translates HTTP; persistence goes through a service, where the"
                  + " business rules and transactions live");

  @ArchTest
  static final ArchRule DOMAIN_DOES_NOT_DEPEND_ON_INFRASTRUCTURE =
      noClasses()
          .that()
          .resideInAnyPackage(modules(Stream.concat(FEATURES.stream(), CORE.stream()).toList()))
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(modules(INFRASTRUCTURE))
          .because(
              "infrastructure/ (auth, observability, http) is wired in by configuration (filters,"
                  + " interceptors, beans): the domain gets the user and the correlation id from"
                  + " Spring, not from them");

  @ArchTest
  static final ArchRule EVENTS_DOES_NOT_DEPEND_ON_OTHER_MODULES =
      noClasses()
          .that()
          .resideInAPackage(module(EVENTS))
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              modules(Stream.of(FEATURES, CORE, INFRASTRUCTURE).flatMap(List::stream).toList()))
          .because(
              "messaging/ is generic plumbing (streams, retries, outbox): the handlers in each module"
                  + " depend on it, never the other way around");

  @ArchTest
  static final ArchRule HANDLERS_USE_SERVICES_NOT_OTHER_MODULES_REPOSITORIES =
      classes()
          .that()
          .implement(MessageHandler.class)
          .should(notDependOnRepositoriesOfOtherModules())
          .allowEmptyShould(false)
          .because(
              "a message handler, like a controller, is an entry point: it uses the domain"
                  + " services of other modules, which own their tables and transactions");

  @ArchTest
  static final ArchRule EVERY_CLASS_BELONGS_TO_A_KNOWN_MODULE =
      classes()
          .should()
          .resideInAnyPackage(
              Stream.concat(
                      Stream.of(ROOT),
                      Stream.of(FEATURES, CORE, INFRASTRUCTURE, List.of(EVENTS))
                          .flatMap(List::stream)
                          .map(ArchitectureTest::module))
                  .toArray(String[]::new))
          .because(
              "a new package forces a decision on where it goes: add it to a list in"
                  + " ArchitectureTest and give it its rules");

  private static ArchCondition<JavaClass> notDependOnRepositoriesOfOtherModules() {
    return new ArchCondition<>("not depend on repositories of other modules") {
      @Override
      public void check(JavaClass handler, ConditionEvents events) {
        for (Dependency dependency : handler.getDirectDependenciesFromSelf()) {
          JavaClass target = dependency.getTargetClass();
          boolean repository =
              target.isAssignableTo(Repository.class)
                  || target.isAnnotatedWith(org.springframework.stereotype.Repository.class);
          if (repository && !moduleOf(target).equals(moduleOf(handler))) {
            events.add(SimpleConditionEvent.violated(dependency, dependency.getDescription()));
          }
        }
      }
    };
  }

  /**
   * The module a class belongs to: {@code feature.x} for {@code ...feature.x.messaging.Y}, {@code
   * messaging} for {@code ...messaging.Y}, and the empty string for the root package.
   */
  private static String moduleOf(JavaClass javaClass) {
    String pkg = javaClass.getPackageName();
    return Stream.of(FEATURES, CORE, INFRASTRUCTURE, List.of(EVENTS))
        .flatMap(List::stream)
        .filter(name -> pkg.equals(ROOT + "." + name) || pkg.startsWith(ROOT + "." + name + "."))
        .findFirst()
        .orElse("");
  }

  private static String module(String name) {
    return ROOT + "." + name + "..";
  }

  private static String[] modules(List<String> names) {
    return names.stream().map(ArchitectureTest::module).toArray(String[]::new);
  }
}
