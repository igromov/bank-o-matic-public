package app.bankomatic

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class BankOMaticApplication

fun main(args: Array<String>) {
    runApplication<BankOMaticApplication>(*args)
}
