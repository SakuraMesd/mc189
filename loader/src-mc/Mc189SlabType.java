/** Половина полублока: низ, верх, двойной. */
public enum Mc189SlabType implements nw {
    BOTTOM("bottom"), TOP("top"), DOUBLE("double");

    final String name;

    Mc189SlabType(String name) { this.name = name; }

    public String l() { return name; } // getName

    public String toString() { return name; }
}
