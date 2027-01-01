package net.bytebuddy.matcher;

import org.junit.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

public class StringMatcherIgnoreCaseTest {

    @Test
    public void testGreekFinalSigma() {
        // Uppercase sigma has different lowercase forms inside a word and at its end.
        String name = "\u039f\u03a3";
        String suffix = "\u03c3";
        assertThat(new StringMatcher(suffix, StringMatcher.Mode.ENDS_WITH_IGNORE_CASE).matches(name), is(true));
        assertThat(new StringMatcher(suffix, StringMatcher.Mode.CONTAINS_IGNORE_CASE).matches(name), is(true));
        assertThat(new StringMatcher(name, StringMatcher.Mode.STARTS_WITH_IGNORE_CASE).matches(name + "\u0391"), is(true));
    }

    @Test
    public void testEmptyAndLongerPatterns() {
        for (StringMatcher.Mode mode : new StringMatcher.Mode[]{StringMatcher.Mode.STARTS_WITH_IGNORE_CASE,
                StringMatcher.Mode.ENDS_WITH_IGNORE_CASE, StringMatcher.Mode.CONTAINS_IGNORE_CASE}) {
            assertThat(new StringMatcher("", mode).matches(""), is(true));
            assertThat(new StringMatcher("abc", mode).matches("ab"), is(false));
        }
    }
}
