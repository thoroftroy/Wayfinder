package dev.wonderdesk.wayfinder

import org.junit.Assert.assertEquals
import org.junit.Test

class ComputerPathTest {
    @Test fun insideHome() = assertEquals(listOf("Home" to "/home/a", "Music" to "/home/a/Music", "Old" to "/home/a/Music/Old"), computerPath("/home/a/Music/Old", "/home/a/"))
    @Test fun homeItself() = assertEquals(listOf("Home" to "/home/a"), computerPath("/home/a", "/home/a"))
    @Test fun outsideHome() = assertEquals(listOf("/" to "/", "home" to "/home", "ab" to "/home/ab"), computerPath("/home/ab", "/home/a"))
    @Test fun rootAndNoHome() = assertEquals(listOf("/" to "/"), computerPath("/", ""))
}
