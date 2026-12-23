package io.github.leonardccna.clinic;

/** Kenyan mobile numbers, kept in one form so that 0712 345 678 and +254712345678 are one patient. */
final class Phones {
    private Phones() {}

    static String normal(String text) {
        String digits = text.replaceAll("[\\s()-]", "");
        String local = digits.replaceFirst("^(\\+?254|0)", "");
        if (!digits.matches("(\\+?254|0)[17]\\d{8}")) {
            throw Problem.invalid("\"" + text + "\" is not a Kenyan mobile number; write it like 0712 345 678");
        }
        return "+254" + local;
    }
}
