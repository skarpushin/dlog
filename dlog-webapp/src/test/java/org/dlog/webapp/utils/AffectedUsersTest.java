package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class AffectedUsersTest {

  @Test
  void listsTheUsersSortedAndJoined() {
    assertEquals("alice, bob", AffectedUsers.format(Set.of("bob", "alice")));
    assertEquals("", AffectedUsers.format(Set.of()));
  }

  @Test
  void listsAtMostTenUsersFollowedByAnEllipsis() {
    Set<String> elevenUsers =
        IntStream.rangeClosed(1, 11).mapToObj(i -> "user" + i).collect(Collectors.toSet());

    assertEquals(
        "user1, user10, user11, user2, user3, user4, user5, user6, user7, user8, ...",
        AffectedUsers.format(elevenUsers));
  }
}
