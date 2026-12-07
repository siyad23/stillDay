package dev.stillday.app.ui

import dev.stillday.domain.Course

private val courseOrder = compareBy<Course, String>(String.CASE_INSENSITIVE_ORDER) { it.name.trim() }
    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.code.trim() }
    .thenBy { it.id }

internal fun Iterable<Course>.alphabeticalCourses(): List<Course> = sortedWith(courseOrder)
