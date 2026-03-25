import ru.ifmo.se.pokemon.Battle;

public class Main {

    public static void main(String[] args) {
        Battle b = new Battle();

        b.addAlly(new Florges("Rosalina", 40));
        b.addAlly(new Floette("Petunia", 38));
        b.addAlly(new Flabebe("Daisy", 35));
        b.addAlly(new Florges("Lily", 37));
        b.addAlly(new Floette("Violet", 36));
        b.addAlly(new Flabebe("Iris", 34));

        b.addFoe(new Skarmory("Steelwing", 36));
        b.addFoe(new Ninjask("Buzzer", 38));
        b.addFoe(new Nincada("Digger", 35));
        b.addFoe(new Skarmory("Ironclad", 34));
        b.addFoe(new Ninjask("Dasher", 37));
        b.addFoe(new Nincada("Burrower", 33));

        b.go();
    }
}