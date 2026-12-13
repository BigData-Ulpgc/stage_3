/**
 * The role coordinator: the one worker that holds the COORDINATOR lease seeds the books and
 * requeues the claims whose lease expired (coordination contract v2, §5 and §6).
 */
package es.ulpgc.bigdata.core.application.coordinate;
