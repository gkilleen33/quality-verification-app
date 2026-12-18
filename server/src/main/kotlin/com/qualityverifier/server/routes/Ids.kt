package com.qualityverifier.server.routes

import java.util.UUID

/**
 * Whether this could be an id at all.
 *
 * Every id in this schema is a uuid and every query casts with `?::uuid`, which throws
 * inside Postgres on anything malformed — so without this check a junk id in a path is a
 * 500 rather than a 404. Shared between the phone's routes and the portal's because both
 * take ids from a URL and neither should answer differently.
 */
internal fun isUuid(value: String): Boolean =
    runCatching { UUID.fromString(value) }.isSuccess

/**
 * A uuid as PostgreSQL's `uuid` type reads it: 8-4-4-4-12 hex digits. Stricter than [isUuid],
 * whose UUID.fromString takes "1-1-1-1-1", and so takes a phone number typed in five
 * hyphenated groups ("07-12-34-56-78"). Used where that leniency matters: the AI reply report
 * route (row 102), where the cast would refuse the id with a 500, and the Users search, where a
 * number must stay a number (row 73).
 */
internal fun isCanonicalUuid(value: String): Boolean = CANONICAL_UUID.matches(value)

private val CANONICAL_UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
