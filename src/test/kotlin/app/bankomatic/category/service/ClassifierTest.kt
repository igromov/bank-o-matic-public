package app.bankomatic.category.service

import io.kotest.matchers.shouldBe
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.ClassSource
import app.bankomatic.category.model.Classification
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.model.MerchantRule
import app.bankomatic.category.model.Taxonomy
import app.bankomatic.category.model.BankHint
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class ClassifierTest {

    private fun rule(kind: Kind, category: String?) = MerchantRule("key", kind, category, LocalDateTime.now())

    private fun classify(
        direction: Direction,
        bankCategory: String?,
        hint: BankHint?,
        rule: MerchantRule? = null,
        accountType: AccountType = AccountType.CURRENT,
        counterpartyAccountType: AccountType? = null,
        ownCard: Boolean = false
    ) = Classifier.classify(
        ClassifierFacts(direction, bankCategory, hint, accountType, counterpartyAccountType, ownCard),
        rule
    )

    @Test
    fun `возврат без категории уменьшает траты а известная расходная категория сохраняется`() {
        classify(Direction.CREDIT, null, BankHint.REFUND) shouldBe Classification(Kind.EXPENSE, null, ClassSource.BANK)
        classify(Direction.CREDIT, "Фастфуд", BankHint.REFUND) shouldBe Classification(Kind.EXPENSE, "Фастфуд", ClassSource.BANK)
    }

    @Test
    fun `запомненный получатель важнее маркеров банка`() {
        classify(Direction.DEBIT, "Переводы", BankHint.SELF, rule(Kind.EXPENSE, "Парковки")) shouldBe
            Classification(Kind.EXPENSE, "Парковки", ClassSource.RULE)
    }

    @Test
    fun `явный маркер перевода себе делает операцию перемещением`() {
        classify(Direction.DEBIT, "Переводы", BankHint.SELF) shouldBe
            Classification(Kind.TRANSFER, Taxonomy.SELF_TRANSFER, ClassSource.BANK)
        classify(Direction.DEBIT, "Переводы", BankHint.DEPOSIT) shouldBe
            Classification(Kind.TRANSFER, Taxonomy.DEPOSITS, ClassSource.BANK)
    }

    @Test
    fun `своя карта на той стороне — перевод себе, даже если банк назвал это пополнением`() {
        classify(Direction.CREDIT, "Пополнения", null, ownCard = true) shouldBe
            Classification(Kind.TRANSFER, Taxonomy.SELF_TRANSFER, ClassSource.BANK)
        classify(Direction.CREDIT, null, BankHint.TOP_UP, ownCard = true) shouldBe
            Classification(Kind.TRANSFER, Taxonomy.SELF_TRANSFER, ClassSource.BANK)
        classify(Direction.CREDIT, null, BankHint.TOP_UP) shouldBe
            Classification(Kind.INCOME, Taxonomy.TOP_UP, ClassSource.BANK)
        // Вклад остаётся вкладом.
        classify(Direction.DEBIT, null, BankHint.DEPOSIT, ownCard = true) shouldBe
            Classification(Kind.TRANSFER, Taxonomy.DEPOSITS, ClassSource.BANK)
    }

    @Test
    fun `перевод на совместный счёт — трата, операции самого счёта — не мои траты`() {
        classify(Direction.DEBIT, "Переводы", BankHint.SELF, counterpartyAccountType = AccountType.JOINT) shouldBe
            Classification(Kind.EXPENSE, Taxonomy.SHARED_ACCOUNT, ClassSource.BANK)
        classify(Direction.CREDIT, "Переводы", BankHint.SELF, counterpartyAccountType = AccountType.JOINT) shouldBe
            Classification(Kind.EXPENSE, Taxonomy.SHARED_ACCOUNT, ClassSource.BANK)
        // Покупка с совместного счёта не становится тратой и по запомненному получателю.
        classify(Direction.DEBIT, "Супермаркеты", null, rule(Kind.EXPENSE, "Супермаркеты"), accountType = AccountType.JOINT) shouldBe
            Classification(Kind.TRANSFER, Taxonomy.JOINT_MOVEMENT, ClassSource.BANK)
    }

    @Test
    fun `категория банка переходит в нашу вместе с видом`() {
        classify(Direction.DEBIT, "Супермаркеты", null) shouldBe
            Classification(Kind.EXPENSE, "Супермаркеты", ClassSource.BANK)
        classify(Direction.CREDIT, "Бонусы", null) shouldBe
            Classification(Kind.INCOME, "Бонусы", ClassSource.BANK)
        classify(Direction.DEBIT, "Вклады", null) shouldBe
            Classification(Kind.TRANSFER, "Вклады", ClassSource.BANK)
    }

    @Test
    fun `переводы людям в обе стороны — трата, входящий её уменьшает`() {
        classify(Direction.DEBIT, "Переводы", null) shouldBe
            Classification(Kind.EXPENSE, Taxonomy.PEOPLE, ClassSource.BANK)
        classify(Direction.CREDIT, "Переводы", null) shouldBe
            Classification(Kind.EXPENSE, Taxonomy.PEOPLE, ClassSource.BANK)
    }

    @Test
    fun `без категории вид определяется направлением`() {
        classify(Direction.DEBIT, "Неизвестная", null) shouldBe
            Classification(Kind.EXPENSE, null, ClassSource.BANK)
        classify(Direction.CREDIT, null, null) shouldBe
            Classification(Kind.INCOME, null, ClassSource.BANK)
    }

    @Test
    fun `категории таксономии не повторяются между группами`() {
        val names = Taxonomy.GROUPS.flatMap { it.categories }
        names.size shouldBe names.toSet().size
    }
}
