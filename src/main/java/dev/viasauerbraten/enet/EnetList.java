package dev.viasauerbraten.enet;

/**
 * Intrusive doubly linked list with a sentinel, a 1:1 port of enet's list.c so that the
 * iterator-heavy code of protocol.c / peer.c can be transcribed literally.
 */
final class EnetList {

    /** List node; every queued ENet command extends this (like ENetListNode in C). */
    static class Node {
        Node next, previous;
    }

    final Node sentinel = new Node();

    EnetList() { clear(); }

    void clear() {
        sentinel.next = sentinel;
        sentinel.previous = sentinel;
    }

    Node begin() { return sentinel.next; }

    Node end() { return sentinel; }

    boolean isEmpty() { return sentinel.next == sentinel; }

    Node front() { return sentinel.next; }

    Node back() { return sentinel.previous; }

    static Node next(Node n) { return n.next; }

    static Node previous(Node n) { return n.previous; }

    /** Inserts {@code data} before {@code position}. */
    static Node insert(Node position, Node data) {
        data.previous = position.previous;
        data.next = position;
        data.previous.next = data;
        position.previous = data;
        return data;
    }

    static Node remove(Node position) {
        position.previous.next = position.next;
        position.next.previous = position.previous;
        return position;
    }

    /** Moves the range [dataFirst, dataLast] (inclusive) before {@code position}. */
    static Node move(Node position, Node dataFirst, Node dataLast) {
        Node first = dataFirst, last = dataLast;
        first.previous.next = last.next;
        last.next.previous = first.previous;
        first.previous = position.previous;
        last.next = position;
        first.previous.next = first;
        position.previous = last;
        return first;
    }

    int size() {
        int n = 0;
        for (Node c = begin(); c != end(); c = c.next) n++;
        return n;
    }
}
