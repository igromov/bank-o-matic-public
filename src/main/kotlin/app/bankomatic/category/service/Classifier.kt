package app.bankomatic.category.service

import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.ClassSource
import app.bankomatic.category.model.Classification
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.model.MerchantRule
import app.bankomatic.category.model.Taxonomy
import app.bankomatic.category.model.BankHint
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind

/**
 * Вид и категория операции — без правил с приоритетами, по короткой цепочке:
 *  0. совместный счёт: операции самого счёта — не мои траты (они уже посчитаны переводом туда),
 *     перевод на него — трата «Общий счёт»;
 *  1. запомненный получатель (пользователь однажды сказал «для всех его операций»);
 *  2. явный маркер банка (перевод себе, вклад, брокер, пополнение из другого банка) или своя карта
 *     на той стороне перевода;
 *  3. категория банка через [Taxonomy];
 *  4. иначе — без категории, вид по направлению.
 *
 * Ручная правка конкретной операции (MANUAL) сюда не доходит — её не пересчитывают.
 */
object Classifier {

    fun classify(facts: ClassifierFacts, rule: MerchantRule?): Classification {
        // Совместный счёт — раньше запомненных получателей: «Пятёрочка» с общего счёта не моя трата,
        // даже если её получатель запомнен как «Супермаркеты».
        if (facts.accountType == AccountType.JOINT) return transfer(Taxonomy.JOINT_MOVEMENT)
        if (facts.counterpartyAccountType == AccountType.JOINT) {
            return Classification(Kind.EXPENSE, Taxonomy.SHARED_ACCOUNT, ClassSource.BANK)
        }

        if (rule != null) return Classification(rule.kind, rule.category, ClassSource.RULE)

        when (facts.bankHint) {
            BankHint.SELF -> return transfer(Taxonomy.SELF_TRANSFER)
            BankHint.DEPOSIT -> return transfer(Taxonomy.DEPOSITS)
            BankHint.INVEST -> return transfer(Taxonomy.INVESTMENTS)
            BankHint.REFUND -> return Classification(
                Kind.EXPENSE, Taxonomy.fromBank(facts.bankCategory)?.takeIf { it.kind == Kind.EXPENSE }?.name, ClassSource.BANK
            )
            // Пополнение с карты другого банка — доход, но не со своей карты.
            BankHint.TOP_UP -> if (!facts.ownCard) return Classification(Kind.INCOME, Taxonomy.TOP_UP, ClassSource.BANK)
            null -> Unit
        }
        if (facts.ownCard) return transfer(Taxonomy.SELF_TRANSFER)

        val info = Taxonomy.fromBank(facts.bankCategory)
        if (info != null) return Classification(info.kind, info.name, ClassSource.BANK)

        val kind = if (facts.direction == Direction.DEBIT) Kind.EXPENSE else Kind.INCOME
        return Classification(kind, null, ClassSource.BANK)
    }

    private fun transfer(category: String) = Classification(Kind.TRANSFER, category, ClassSource.BANK)
}
