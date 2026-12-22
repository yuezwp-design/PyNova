package com.yuez.yupy;

/** 学习模块内容：章节顺序对齐教材《Python 程序设计项目化教程》，
 *  讲解与示例均为原创编写，离线内置。 */
public final class LearnData {
    private LearnData() {}

    public static final class Chapter {
        public final String title;
        public final String sub;
        public final String intro;
        /** {小节标题, 讲解, 示例代码(可空)} */
        public final String[][] sections;
        /** {文件名, 代码} */
        public final String[][] examples;
        public final String exercises;
        public final String more;

        Chapter(String title, String sub, String intro, String[][] sections,
                String[][] examples, String exercises, String more) {
            this.title = title;
            this.sub = sub;
            this.intro = intro;
            this.sections = sections;
            this.examples = examples;
            this.exercises = exercises;
            this.more = more;
        }
    }

    private static String[] s(String h, String body, String code) {
        return new String[]{h, body, code};
    }

    private static String[] ex(String name, String code) {
        return new String[]{name, code};
    }

    public static final Chapter[] CHAPTERS = {
        new Chapter("第1章 Python概述", "认识 Python 与开发环境",
            "Python 是一门语法简洁、用途广泛的编程语言，广泛用于数据分析、人工智能、Web 开发和自动化脚本。PyNova 内置 Python " + BuildConfig.PY_VERSION + "，写完点运行按钮就能看到结果，不需要另外安装环境。",
            new String[][]{
                s("Python 能做什么",
                  "日常能碰到的很多系统背后都有 Python：网站后端、爬虫、数据报表、机器学习模型、运维脚本。它的特点是上手快、库丰富，同一件事往往几行代码就能完成，特别适合初学者建立编程思维。",
                  "print('你好，Python')\nprint('1 + 1 =', 1 + 1)"),
                s("第一个程序",
                  "print() 把内容输出到控制台，是最常用的调试手段。括号里可以放字符串、数字，也可以用逗号隔开放多个值，输出时自动用空格连接。字符串要用引号包起来，单引号双引号都可以。",
                  "name = '小明'\nage = 18\nprint(name, '今年', age, '岁')"),
                s("注释与缩进",
                  "# 后面的内容是注释，运行时会被忽略，用来给代码做说明。Python 用缩进来表示代码块的层级，一般每级 4 个空格，同一块的缩进必须一致，这是初学者最容易出错的地方。",
                  "# 这是一行注释\nif True:\n    print('缩进 4 个空格')"),
                s("在 PyNova 里学习",
                  "每章的示例都可以一键打开到编辑器，改几个数字再运行，对比结果变化，理解会快很多。遇到不懂的点「AI 分析」，把本章内容发给 AI 继续追问。",
                  ""),
            },
            new String[][]{
                ex("第1章-你好.py", "print('你好，PyNova！')\nprint('这是我的第一个 Python 程序')\nprint(2026, '年开始学 Python')\n"),
                ex("第1章-计算器.py", "a = 12\nb = 5\nprint('和', a + b)\nprint('差', a - b)\nprint('积', a * b)\nprint('商', a / b)\nprint('余数', a % b)\n"),
            },
            "1. 输出你的名字、学校和专业，每项一行。\n2. 计算 365 天有多少小时、多少分钟。\n3. 把示例里的数字改掉，观察输出变化。",
            "进阶：了解解释器与编译器的区别；认识 IDLE、PyCharm、VS Code 等工具；Python 官网 docs.python.org 有中文文档。"),

        new Chapter("第2章 Python语法基础", "变量、数据类型与运算符",
            "这一章是地基：变量怎么命名、有哪些基本数据类型、运算符怎么用。把这章吃透，后面所有章节都会顺很多。",
            new String[][]{
                s("变量与命名",
                  "变量就是给数据起个名字，赋值用等号。命名只能用字母、数字和下划线，不能以数字开头，区分大小写。习惯上用小写加下划线，如 student_name。Python 不用提前声明类型，赋什么值就是什么类型。",
                  "score = 95\nstudent_name = '小红'\nprint(student_name, score)\nscore = 100\nprint('改后', score)"),
                s("基本数据类型",
                  "常用类型：int 整数、float 小数、str 字符串、bool 布尔（True/False）。用 type() 可以查看类型。不同类型之间用 int()、float()、str() 转换，注意字符串转数字时内容必须是数字。",
                  "print(type(10), type(3.14), type('hi'), type(True))\nprint(int('42') + 8)\nprint(str(100) + '分')"),
                s("输入与输出",
                  "input() 从键盘读一行，读到的永远是字符串，要做数学运算先转换。print() 可以用 f-string 格式化：字符串前加 f，花括号里放变量，排版最方便。",
                  "name = input('你叫什么名字？')\nage = int(input('今年几岁？'))\nprint(f'{name} 明年 {age + 1} 岁')"),
                s("运算符",
                  "算术：+ - * /（真除法）//（整除）%（取余）**（乘方）。比较：== != > < >= <=，结果是布尔值。逻辑：and or not。赋值复合写法 += -= *= 能少写很多重复代码。",
                  "print(7 // 2, 7 % 2, 2 ** 10)\nx = 10\nx += 5\nprint(x, x > 12 and x < 20)"),
            },
            new String[][]{
                ex("第2章-成绩换算.py", "score = float(input('输入百分制成绩：'))\nprint(f'成绩 {score} 分')\nprint('是否及格：', score >= 60)\nprint('换算成五分制约', round(score / 20, 1))\n"),
                ex("第2章-温度转换.py", "c = float(input('摄氏温度：'))\nf = c * 9 / 5 + 32\nprint(f'{c}℃ = {f:.1f}℉')\n"),
            },
            "1. 输入长和宽，输出矩形面积和周长。\n2. 输入一个三位数，分别输出百位、十位、个位。\n3. 判断输入的年份是否为闰年（能被4整除且不能被100整除，或能被400整除）。",
            "进阶：进制转换 bin()/oct()/hex()；round() 四舍五入的银行家规则；is 与 == 的区别。"),

        new Chapter("第3章 Python常用语句", "条件判断与循环",
            "程序的骨架就是顺序、分支、循环三种结构。这一章掌握 if 判断和 for/while 循环，就能写出真正有逻辑的程序。",
            new String[][]{
                s("if 条件判断",
                  "if 后面跟条件，成立执行缩进块；elif 是多分支；else 是兜底。条件可以组合：and 两边都真、or 一边真、not 取反。注意判断相等用 ==，单个 = 是赋值。",
                  "score = 85\nif score >= 90:\n    print('优秀')\nelif score >= 60:\n    print('及格')\nelse:\n    print('不及格')"),
                s("for 循环与 range",
                  "for 遍历一个序列逐个处理。range(开始, 结束, 步长) 生成整数序列，结束值不包含。range(5) 是 0 到 4，这是最常见的用法。",
                  "total = 0\nfor i in range(1, 101):\n    total += i\nprint('1到100的和', total)"),
                s("while 循环",
                  "while 在条件成立时反复执行，适合不知道循环次数的场景，如猜数字、菜单选择。要确保条件最终能变假，否则死循环；控制台长按可以停止程序。",
                  "n = 1\nwhile n <= 5:\n    print('第', n, '次')\n    n += 1"),
                s("break 与 continue",
                  "break 立刻跳出整个循环；continue 跳过本轮剩下的代码进入下一轮。循环后面还能接 else，循环正常结束（没被 break）时执行。",
                  "for i in range(1, 11):\n    if i == 3:\n        continue\n    if i == 7:\n        break\n    print(i)"),
            },
            new String[][]{
                ex("第3章-猜数字.py", "import random\n\nanswer = random.randint(1, 100)\ncount = 0\nwhile True:\n    try:\n        guess = int(input('猜一个1-100的数：'))\n    except EOFError:\n        print('已退出')\n        break\n    except ValueError:\n        print('请输入数字')\n        continue\n    count += 1\n    if guess < answer:\n        print('太小了')\n    elif guess > answer:\n        print('太大了')\n    else:\n        print(f'猜对了，一共猜了{count}次')\n        break\n"),
                ex("第3章-九九乘法表.py", "for i in range(1, 10):\n    row = ''\n    for j in range(1, i + 1):\n        row += f'{j}x{i}={i * j}\\t'\n    print(row)\n"),
            },
            "1. 输出 1-100 里所有偶数的和。\n2. 判断一个数是不是素数。\n3. 用循环打印直角三角形星号图（5行）。",
            "进阶：enumerate() 同时拿下标和值；三元表达式 a if cond else b；循环嵌套的执行次数估算。"),

        new Chapter("第4章 字符串", "文本的创建、切片与常用方法",
            "字符串是处理文本的核心类型：聊天记录、文件内容、网页数据本质都是字符串。这一章学索引切片和最常用的字符串方法。",
            new String[][]{
                s("索引与切片",
                  "每个字符有下标，从 0 开始，负数从末尾数。切片 s[开始:结束:步长] 取一段，结束不包含。字符串不可变，修改要生成新字符串。",
                  "s = 'Python'\nprint(s[0], s[-1])\nprint(s[0:3], s[::-1])\nprint(len(s))"),
                s("常用方法",
                  "upper/lower 大小写，strip 去两端空白，split 按分隔符拆成列表，join 把列表拼回字符串，replace 替换，find 查找位置。方法调用不改变原字符串，记得接住返回值。",
                  "text = '  hello,python,world  '\nprint(text.strip().upper())\nparts = 'a,b,c'.split(',')\nprint(parts, '-'.join(parts))"),
                s("查找与判断",
                  "in 判断子串是否存在；startswith/endswith 判断开头结尾；isdigit/isalpha 判断字符类型，常用来校验输入。",
                  "phone = '13800138000'\nprint(phone.startswith('138'), phone.isdigit(), len(phone))\nprint('py' in 'python')"),
                s("格式化输出",
                  "f-string 是现在的主流：f'{变量:格式}'，如 {price:.2f} 保留两位小数，{n:05d} 补零到五位，{rate:.1%} 百分比。对齐用 < > ^ 加宽度。",
                  "price = 9.9\nprint(f'价格 {price:.2f} 元')\nprint(f'编号 {7:05d}')\nprint(f'完成率 {0.856:.1%}')"),
            },
            new String[][]{
                ex("第4章-单词统计.py", "text = input('输入一句英文：')\nwords = text.split()\nprint('单词个数', len(words))\nprint('最长的单词', max(words, key=len, default='（空）'))\nprint('全部大写', text.upper())\n"),
                ex("第4章-回文判断.py", "s = input('输入一串字符：')\nif s == s[::-1]:\n    print('是回文')\nelse:\n    print('不是回文')\n"),
            },
            "1. 统计一句话里某个字母出现的次数。\n2. 把手机号中间四位替换成 ****。\n3. 输入姓名和成绩，用 f-string 对齐打印成表格行。",
            "进阶：正则表达式 re 模块做复杂匹配；编码 utf-8 与 gbk；字符串驻留与性能。"),

        new Chapter("第5章 列表、元组和字典", "三大容器类型",
            "单个变量装不下批量数据时用容器：列表有序可改、元组有序不可改、字典用键找值。这一章是写实际程序用得最多的部分。",
            new String[][]{
                s("列表",
                  "列表用方括号，元素可增删改。append 末尾添加，insert 指定位置插入，remove 按值删除，pop 按下标删除，sort 排序，len 长度。索引切片规则和字符串相同。",
                  "scores = [88, 95, 72]\nscores.append(100)\nscores.sort(reverse=True)\nprint(scores, len(scores), sum(scores) / len(scores))"),
                s("元组与解包",
                  "元组用圆括号，创建后不能改，适合表示固定数据如坐标、日期。解包能一次把多个值赋给多个变量，交换两个变量一行搞定。",
                  "point = (3, 5)\nx, y = point\nprint(x, y)\na, b = 1, 2\na, b = b, a\nprint(a, b)"),
                s("字典",
                  "字典是键值对集合，用键查值速度很快。get() 取值带默认值不报错；keys/values/items 遍历；in 判断键是否存在。统计计数、配置、缓存都常用字典。",
                  "student = {'name': '小明', 'age': 18}\nstudent['score'] = 95\nprint(student.get('score'), student.get('phone', '无'))\nfor k, v in student.items():\n    print(k, v)"),
                s("列表推导式",
                  "一行生成新列表：[表达式 for 变量 in 序列 if 条件]。简洁且快，是 Python 风格的标志写法，但别嵌套太深影响可读性。",
                  "squares = [x * x for x in range(10)]\nevens = [x for x in range(20) if x % 2 == 0]\nprint(squares)\nprint(evens)"),
            },
            new String[][]{
                ex("第5章-成绩管理.py", "scores = []\nwhile True:\n    try:\n        s = input('输入成绩（q结束）：')\n        if s == 'q':\n            break\n        scores.append(float(s))\n    except EOFError:\n        print('已退出')\n        break\n    except ValueError:\n        print('不是数字，已跳过')\nif scores:\n    print('人数', len(scores))\n    print('最高', max(scores), '最低', min(scores))\n    print('平均', round(sum(scores) / len(scores), 1))\nelse:\n    print('没有输入成绩')\n"),
                ex("第5章-词频统计.py", "text = 'apple banana apple orange banana apple'\ncount = {}\nfor word in text.split():\n    count[word] = count.get(word, 0) + 1\nprint(count)\n"),
            },
            "1. 找出列表中的最大值和它的下标。\n2. 用字典存 3 个同学的成绩，输出最高分同学。\n3. 用列表推导式生成 1-50 里能被3整除的数。",
            "进阶：集合 set 去重与交并集；深拷贝与浅拷贝；sorted() 的 key 参数自定义排序。"),

        new Chapter("第6章 函数", "把代码打包复用",
            "函数把一段逻辑起个名字，随时调用。写好函数是代码从脚本走向工程的第一步：复用、好改、好测。",
            new String[][]{
                s("定义与调用",
                  "def 定义函数，括号里是参数，return 返回结果，没有 return 返回 None。函数先定义后调用；调用时传入的值叫实参。把重复代码抽成函数，改一处全生效。",
                  "def greet(name):\n    return f'你好，{name}'\n\nprint(greet('小明'))\nprint(greet('小红'))"),
                s("参数的几种写法",
                  "位置参数按顺序传；关键字参数按名字传；默认参数不传用默认值；*args 收任意多个位置参数成元组；**kwargs 收关键字参数成字典。默认参数要放在普通参数后面。",
                  "def power(x, n=2):\n    return x ** n\n\nprint(power(3), power(3, 3), power(x=2, n=10))\n\ndef total(*nums):\n    return sum(nums)\n\nprint(total(1, 2, 3, 4))"),
                s("作用域",
                  "函数内定义的变量是局部的，外面访问不到；函数可以读外面的全局变量，但要修改需声明 global，实际项目里尽量用参数和返回值传递数据，少用 global。",
                  "count = 0\n\ndef add():\n    global count\n    count += 1\n\nadd()\nadd()\nprint(count)"),
                s("递归",
                  "函数调用自己叫递归，必须有终止条件。阶乘、斐波那契、目录遍历都适合递归。递归太深会爆栈，Python 默认上限约 1000 层。",
                  "def fact(n):\n    if n <= 1:\n        return 1\n    return n * fact(n - 1)\n\nprint(fact(5), fact(10))"),
            },
            new String[][]{
                ex("第6章-判断素数.py", "def is_prime(n):\n    if n < 2:\n        return False\n    for i in range(2, int(n ** 0.5) + 1):\n        if n % i == 0:\n            return False\n    return True\n\nprimes = [n for n in range(2, 50) if is_prime(n)]\nprint(primes)\n"),
                ex("第6章-斐波那契.py", "def fib(n):\n    a, b = 0, 1\n    result = []\n    for _ in range(n):\n        result.append(a)\n        a, b = b, a + b\n    return result\n\nprint(fib(15))\n"),
            },
            "1. 写函数求圆的面积（半径为参数）。\n2. 写函数判断字符串是否为回文并返回布尔值。\n3. 写函数统计列表的平均值、最大值、最小值并一起返回。",
            "进阶：文档字符串 docstring；类型注解；闭包与装饰器是下一章的内容。"),

        new Chapter("第7章 高级函数", "lambda、map/filter 与装饰器",
            "函数在 Python 里是一等公民：能赋值、能当参数传、能当返回值。这一章的写法在数据处理和框架代码里随处可见。",
            new String[][]{
                s("lambda 匿名函数",
                  "lambda 参数: 表达式，一行定义小函数，常配合 sorted 的 key、map、filter 使用。复杂逻辑还是老老实实 def，可读性优先。",
                  "students = [('小明', 88), ('小红', 95), ('小刚', 72)]\nstudents.sort(key=lambda s: s[1], reverse=True)\nprint(students)"),
                s("map 与 filter",
                  "map 把函数作用到每个元素；filter 按条件筛选。两者返回迭代器，用 list() 转成列表。很多场景列表推导式更直观，两种都会即可。",
                  "nums = [1, 2, 3, 4, 5]\nprint(list(map(lambda x: x * x, nums)))\nprint(list(filter(lambda x: x % 2 == 1, nums)))"),
                s("闭包",
                  "内层函数记住外层变量，即使外层函数已返回，这叫闭包。计数器、配置生成器常用它。修改外层变量要用 nonlocal 声明。",
                  "def make_counter():\n    n = 0\n    def counter():\n        nonlocal n\n        n += 1\n        return n\n    return counter\n\nc = make_counter()\nprint(c(), c(), c())"),
                s("装饰器",
                  "装饰器在不改原函数代码的前提下给它加功能，如计时、日志、权限检查。@符号写在函数上方，本质是把函数传给装饰器再换回新函数。",
                  "import time\n\ndef timer(func):\n    def wrapper(*args, **kwargs):\n        start = time.time()\n        result = func(*args, **kwargs)\n        print(func.__name__, '耗时', round(time.time() - start, 3), '秒')\n        return result\n    return wrapper\n\n@timer\ndef work():\n    return sum(range(1000000))\n\nprint(work())"),
            },
            new String[][]{
                ex("第7章-数据清洗.py", "raw = [' 12 ', 'abc', ' 30', 'x', ' 7 ']\nnums = list(map(int, filter(lambda s: s.strip().isdigit(), raw)))\nprint(nums, sum(nums))\n"),
                ex("第7章-日志装饰器.py", "def log(func):\n    def wrapper(*args, **kwargs):\n        print('调用', func.__name__, args)\n        result = func(*args, **kwargs)\n        print('返回', result)\n        return result\n    return wrapper\n\n@log\ndef add(a, b):\n    return a + b\n\nadd(3, 5)\n"),
            },
            "1. 用 sorted+lambda 按字符串长度排序单词列表。\n2. 用 filter 筛出列表里的及格成绩。\n3. 写一个装饰器，统计函数被调用的次数。",
            "进阶：functools.lru_cache 缓存递归；生成器 yield 惰性求值；迭代器协议。"),

        new Chapter("第8章 文件操作", "读写文本与目录管理",
            "程序要保存数据离不开文件：配置、日志、成绩表、爬取结果。这一章学文本读写和路径处理，注意编码统一用 utf-8。",
            new String[][]{
                s("写入文件",
                  "open(路径, 'w') 打开写入，w 会覆盖原内容，a 是追加。with 语句能自动关闭文件，是推荐写法。写入的是字符串，数字先转 str。",
                  "with open('note.txt', 'w', encoding='utf-8') as f:\n    f.write('第一行\\n')\n    f.write('第二行\\n')\nprint('写入完成')"),
                s("读取文件",
                  "read() 一次读全部；readline() 读一行；for line in f 逐行读，大文件用这种不占内存。读到的行带换行符，strip() 去掉。",
                  "# 先确保文件存在，再读取\nwith open('note.txt', 'w', encoding='utf-8') as f:\n    f.write('第一行\\n第二行\\n')\nwith open('note.txt', 'r', encoding='utf-8') as f:\n    for line in f:\n        print('读到：', line.strip())"),
                s("路径与目录",
                  "os.path.join 拼路径自动处理分隔符；os.path.exists 判断存在；os.listdir 列目录；os.makedirs 建多级目录。相对路径相对于程序运行的当前目录。",
                  "import os\n\nprint('当前目录', os.getcwd())\nprint(os.listdir('.')[:5])\nprint(os.path.join('data', 'a.txt'))"),
                s("CSV 简单处理",
                  "CSV 是逗号分隔的文本表格，Excel 能直接打开。简单场景 split(',') 就够，正式处理用 csv 模块，能正确处理引号和逗号嵌套。",
                  "rows = [['姓名', '成绩'], ['小明', '95'], ['小红', '88']]\nwith open('scores.csv', 'w', encoding='utf-8') as f:\n    for row in rows:\n        f.write(','.join(row) + '\\n')\nprint('已生成 scores.csv')"),
            },
            new String[][]{
                ex("第8章-记事本.py", "while True:\n    try:\n        text = input('写点什么（q退出）：')\n    except EOFError:\n        print('已退出')\n        break\n    if text == 'q':\n        break\n    with open('diary.txt', 'a', encoding='utf-8') as f:\n        f.write(text + '\\n')\nprint('已保存到 diary.txt')\n"),
                ex("第8章-统计行数.py", "name = input('文件名：')\ntry:\n    with open(name, encoding='utf-8') as f:\n        lines = f.readlines()\n    print('共', len(lines), '行')\nexcept FileNotFoundError:\n    print('文件不存在')\n"),
            },
            "1. 把 1-100 写入文件，每行一个数。\n2. 读取成绩文件，计算平均分。\n3. 列出当前目录所有 .py 文件。",
            "进阶：json 模块存结构化数据；pathlib 现代路径写法；二进制模式 rb/wb 复制图片。"),

        new Chapter("第9章 异常", "让程序出错也不崩溃",
            "真实程序总会遇到意外：文件不存在、输入不是数字、网络断开。异常处理让程序优雅地应对，而不是直接崩溃给用户看一堆英文报错。",
            new String[][]{
                s("try-except 基本结构",
                  "可能出错的代码放 try，except 写处理办法。可以按异常类型分别处理；else 是没出错时执行；finally 是无论如何都执行，常用来释放资源。",
                  "try:\n    n = int(input('输入一个整数：'))\n    print(100 / n)\nexcept EOFError:\n    print('已退出')\nexcept ValueError:\n    print('输入的不是整数')\nexcept ZeroDivisionError:\n    print('不能除以 0')"),
                s("常见异常类型",
                  "ValueError 值不合法、TypeError 类型不对、IndexError 下标越界、KeyError 键不存在、FileNotFoundError 文件不存在、ZeroDivisionError 除零。先认识名字，看到报错就能定位。",
                  "data = {'a': 1}\nprint(data.get('b', '没有这个键'))\nnums = [1, 2]\nprint(nums[5] if len(nums) > 5 else '下标越界，先判断长度')"),
                s("主动抛出异常",
                  "raise 可以主动抛异常，用在参数不合法时明确报错，比让程序带着错误数据继续跑更好。自定义异常类继承 Exception 即可。",
                  "def set_age(age):\n    if age < 0 or age > 150:\n        raise ValueError('年龄不合理')\n    return age\n\ntry:\n    print(set_age(200))\nexcept ValueError as e:\n    print('出错：', e)"),
                s("异常处理原则",
                  "只捕获你能处理的异常，不要一个 except Exception 把所有错误吞掉，那样 bug 会被藏起来。报错信息要对用户友好，同时保留关键信息方便排查。",
                  ""),
            },
            new String[][]{
                ex("第9章-安全输入.py", "def input_int(prompt):\n    while True:\n        try:\n            return int(input(prompt))\n        except EOFError:\n            return None\n        except ValueError:\n            print('请输入整数')\n\nage = input_int('年龄：')\nprint('年龄是', age if age is not None else '未输入')\n"),
                ex("第9章-除法计算器.py", "while True:\n    try:\n        expr = input('输入如 10/3（q退出）：')\n    except EOFError:\n        print('已退出')\n        break\n    if expr == 'q':\n        break\n    try:\n        a, b = expr.split('/')\n        print(float(a) / float(b))\n    except (ValueError, ZeroDivisionError) as e:\n        print('计算失败：', e)\n"),
            },
            "1. 输入成绩并判断范围，非法输入给出提示不崩溃。\n2. 读取不存在的文件并友好提示。\n3. 给第6章素数函数加上参数校验。",
            "进阶：traceback 模块记录完整堆栈；断言 assert；日志 logging 代替 print 调试。"),

        new Chapter("第10章 模块", "import 与常用标准库",
            "模块是把代码按功能拆成文件复用。Python 自带庞大的标准库，import 一下就能用；自己写的 .py 文件也是模块。",
            new String[][]{
                s("import 的几种写法",
                  "import 模块名 后用 模块名.函数；from 模块 import 函数 直接用函数名；import 模块 as 别名 缩短名字，如 import numpy as np。只导入需要的部分，代码更清晰。",
                  "import math\nfrom random import randint\nimport datetime as dt\n\nprint(math.sqrt(16), randint(1, 6))\nprint(dt.date.today())"),
                s("常用标准库速览",
                  "math 数学、random 随机、time/datetime 时间、os 系统与路径、json 数据交换、re 正则、collections 高级容器。遇到需求先想想标准库有没有，别急着自己造轮子。",
                  "import random\n\nprint(random.choice(['苹果', '香蕉', '橙子']))\nnums = list(range(1, 11))\nrandom.shuffle(nums)\nprint(nums)"),
                s("自己写模块",
                  "同目录下的 .py 文件可以互相 import。模块被导入时会执行顶层代码，所以测试代码要放在 if __name__ == '__main__': 下面，这样被导入时不执行、直接运行时才执行。",
                  "# 假设同目录有 tools.py，里面定义了 add 函数\n# from tools import add\n# print(add(1, 2))\nprint('本文件直接运行时 __name__ =', __name__)"),
                s("第三方包与 Pip",
                  "标准库之外的包用 Pip 安装，如 requests、numpy。PyNova 的 Pip 页默认清华源，纯 Python 包可直接装，numpy 等原生包已预置。装之前先在快速安装里看看有没有。",
                  "import requests\n\ntry:\n    resp = requests.get('https://example.com', timeout=10)\n    print('状态码', resp.status_code)\nexcept Exception as e:\n    print('网络请求失败（没网或超时）：', e)"),
            },
            new String[][]{
                ex("第10章-随机点名.py", "import random\n\nnames = ['小明', '小红', '小刚', '小丽', '小强']\nrandom.shuffle(names)\nprint('点名顺序：', names)\nprint('抽中：', random.choice(names))\n"),
                ex("第10章-倒计时.py", "import time\n\nfor i in range(5, 0, -1):\n    print(i)\n    time.sleep(1)\nprint('时间到！')\n"),
            },
            "1. 用 random 生成 10 个 1-100 的随机数并排序。\n2. 用 datetime 输出今天是星期几。\n3. 把常用函数写进 tools.py，在主程序里 import 使用。",
            "进阶：包 package 与 __init__.py；虚拟环境 venv；查看模块文档 help()。"),

        new Chapter("第11章 面向对象（上）", "类与对象基础",
            "面向对象把数据和操作数据的方法打包在一起。理解类是模板、对象是实例，就抓住了核心。这一章学定义类、构造方法、属性和方法。",
            new String[][]{
                s("类与对象",
                  "class 定义类，类名习惯首字母大写。用 类名() 创建对象，每个对象有自己的一份属性。把现实事物抽象成类：学生有姓名成绩，能考试能自我介绍。",
                  "class Student:\n    pass\n\ns1 = Student()\ns1.name = '小明'\nprint(s1.name)"),
                s("构造方法 __init__",
                  "__init__ 在创建对象时自动执行，用来初始化属性。第一个参数 self 代表对象本身，属性都挂在 self 上。创建时传入的参数会传给 __init__。",
                  "class Student:\n    def __init__(self, name, score):\n        self.name = name\n        self.score = score\n\ns = Student('小明', 95)\nprint(s.name, s.score)"),
                s("实例方法",
                  "定义在类里的函数叫方法，第一个参数也是 self，调用时不用传。方法可以访问和修改对象的属性，体现数据与行为绑定。",
                  "class Student:\n    def __init__(self, name, score):\n        self.name = name\n        self.score = score\n\n    def intro(self):\n        print(f'我是{self.name}，成绩{self.score}')\n\n    def is_pass(self):\n        return self.score >= 60\n\ns = Student('小红', 88)\ns.intro()\nprint('是否及格', s.is_pass())"),
                s("类属性与实例属性",
                  "写在类里、方法外的属性所有对象共享，如学校名；self.xxx 是每个对象独有的。改类属性影响全部对象，改实例属性只影响自己。",
                  "class Student:\n    school = '第一中学'\n\n    def __init__(self, name):\n        self.name = name\n\nprint(Student('小明').school, Student('小红').school)"),
            },
            new String[][]{
                ex("第11章-银行账户.py", "class Account:\n    def __init__(self, owner, balance=0):\n        self.owner = owner\n        self.balance = balance\n\n    def deposit(self, amount):\n        self.balance += amount\n        print(f'存入{amount}，余额{self.balance}')\n\n    def withdraw(self, amount):\n        if amount > self.balance:\n            print('余额不足')\n            return\n        self.balance -= amount\n        print(f'取出{amount}，余额{self.balance}')\n\nacc = Account('小明', 100)\nacc.deposit(50)\nacc.withdraw(30)\nacc.withdraw(200)\n"),
                ex("第11章-矩形.py", "class Rectangle:\n    def __init__(self, width, height):\n        self.width = width\n        self.height = height\n\n    def area(self):\n        return self.width * self.height\n\n    def perimeter(self):\n        return 2 * (self.width + self.height)\n\nr = Rectangle(5, 3)\nprint('面积', r.area(), '周长', r.perimeter())\n"),
            },
            "1. 定义 Book 类（书名、作者、价格），能打印信息。\n2. 定义 Circle 类，求面积和周长。\n3. 给 Student 类加比较成绩的方法。",
            "进阶：__str__ 定制打印格式；属性命名约定 _private；类方法与静态方法。"),

        new Chapter("第12章 面向对象（下）", "封装、继承与多态",
            "这一章是面向对象的三板斧：封装保护数据、继承复用代码、多态统一接口。理解它们，就能读懂大多数框架代码。",
            new String[][]{
                s("封装",
                  "属性名前加双下划线变成私有，外面不能直接改，只能通过方法访问，方法里可以做校验。用 @property 可以把方法伪装成属性读写，更优雅。",
                  "class Student:\n    def __init__(self, score):\n        self.__score = score\n\n    def get_score(self):\n        return self.__score\n\n    def set_score(self, score):\n        if 0 <= score <= 100:\n            self.__score = score\n        else:\n            print('成绩范围不对')\n\ns = Student(90)\ns.set_score(150)\nprint(s.get_score())"),
                s("继承",
                  "子类继承父类，自动拥有父类的属性和方法，再扩展自己的。super().__init__() 调用父类构造。继承表达 is-a 关系：狗是动物，学生是人。",
                  "class Animal:\n    def __init__(self, name):\n        self.name = name\n\n    def speak(self):\n        print(self.name, '发出声音')\n\nclass Dog(Animal):\n    def speak(self):\n        print(self.name, '汪汪！')\n\nDog('小黄').speak()"),
                s("多态",
                  "不同子类重写同一方法，调用方不用管具体类型，统一调用即可。新增类型不用改调用代码，这是多态的威力，也是开闭原则的体现。",
                  "class Animal:\n    def __init__(self, name):\n        self.name = name\n\n    def speak(self):\n        print(self.name, '发出声音')\n\nclass Dog(Animal):\n    def speak(self):\n        print(self.name, '汪汪！')\n\nclass Cat(Animal):\n    def speak(self):\n        print(self.name, '喵喵！')\n\nfor animal in [Dog('小黄'), Cat('小白')]:\n    animal.speak()"),
                s("魔术方法",
                  "双下划线开头结尾的方法有特殊用途：__str__ 控制 print 输出，__len__ 控制 len()，__eq__ 控制 == 比较。合理实现能让自定义类用起来像内置类型。",
                  "class Point:\n    def __init__(self, x, y):\n        self.x, self.y = x, y\n\n    def __str__(self):\n        return f'({self.x}, {self.y})'\n\n    def __eq__(self, other):\n        return self.x == other.x and self.y == other.y\n\nprint(Point(1, 2), Point(1, 2) == Point(1, 2))"),
            },
            new String[][]{
                ex("第12章-员工系统.py", "class Employee:\n    def __init__(self, name, salary):\n        self.name = name\n        self.salary = salary\n\n    def bonus(self):\n        return self.salary * 0.1\n\nclass Manager(Employee):\n    def bonus(self):\n        return self.salary * 0.3\n\nfor e in [Employee('小明', 8000), Manager('王经理', 20000)]:\n    print(e.name, '奖金', e.bonus())\n"),
                ex("第12章-图形面积.py", "import math\n\nclass Shape:\n    def area(self):\n        return 0\n\nclass Circle(Shape):\n    def __init__(self, r):\n        self.r = r\n\n    def area(self):\n        return math.pi * self.r ** 2\n\nclass Square(Shape):\n    def __init__(self, side):\n        self.side = side\n\n    def area(self):\n        return self.side ** 2\n\nfor shape in [Circle(2), Square(3)]:\n    print(round(shape.area(), 2))\n"),
            },
            "1. 给 Account 类把余额改成私有属性并校验。\n2. 写 Vehicle 父类和 Car、Bike 子类，各自重写 run 方法。\n3. 给 Student 实现 __str__ 和按成绩比较的 __lt__。",
            "进阶：抽象基类 abc；多重继承与 MRO；dataclass 快速定义数据类。"),

        new Chapter("第13章 飞机大战", "综合项目：控制台版射击游戏",
            "综合项目把前面所有知识串起来：类、循环、随机、碰撞检测。教材里是图形版，PyNova 里先做控制台版，用字符画战场，逻辑和图形版完全一致，理解了再迁移到 pygame 也不难。",
            new String[][]{
                s("游戏设计思路",
                  "战场是一个二维网格：玩家飞机在底部左右移动，敌机从顶部随机出现往下掉，子弹向上飞。每一帧更新所有对象位置，检测碰撞，刷新画面。图形版只是把字符换成图片。",
                  ""),
                s("用类管理游戏对象",
                  "飞机、敌机、子弹都用类表示，各自保存坐标。主循环负责生成敌机、移动、碰撞、计分。这正是面向对象适合做游戏的原因：每个对象管好自己。",
                  "class Plane:\n    def __init__(self, x, y):\n        self.x = x\n        self.y = y\n\nplayer = Plane(5, 9)\nprint('玩家位置', player.x, player.y)"),
                s("碰撞检测",
                  "两个对象坐标重合或相邻就算撞上。子弹和敌机同格：敌机消失、得分加一；敌机和玩家同格：游戏结束。图形版用矩形重叠判断，原理相同。",
                  "bullet = (5, 3)\nenemy = (5, 3)\nprint('撞上了' if bullet == enemy else '没撞上')"),
                s("操作说明",
                  "打开下面的完整示例运行：输入 a 左移、d 右移、f 发射、直接回车等待一回合、q 退出。敌机落到底部或撞上玩家扣命，三条命用完结束。",
                  ""),
            },
            new String[][]{
                ex("第13章-飞机大战.py",
                   "import random\n\nW, H = 11, 10\n\nclass Obj:\n    def __init__(self, x, y):\n        self.x, self.y = x, y\n\nplayer = Obj(W // 2, H - 1)\nbullets, enemies = [], []\nscore, lives, turn = 0, 3, 0\n\ndef draw():\n    grid = [['.'] * W for _ in range(H)]\n    for e in enemies:\n        if 0 <= e.y < H:\n            grid[e.y][e.x] = 'V'\n    for b in bullets:\n        if 0 <= b.y < H:\n            grid[b.y][b.x] = '|'\n    grid[player.y][player.x] = 'A'\n    print('\\n'.join(''.join(row) for row in grid))\n    print(f'得分 {score}  生命 {lives}  回合 {turn}')\n\nprint('飞机大战：a左移 d右移 f发射 回车等待 q退出')\nwhile lives > 0:\n    turn += 1\n    if turn % 2 == 1:\n        enemies.append(Obj(random.randrange(W), 0))\n    draw()\n    try:\n        cmd = input('操作：').strip().lower()\n    except EOFError:\n        print('已退出')\n        break\n    if cmd == 'q':\n        break\n    if cmd == 'a' and player.x > 0:\n        player.x -= 1\n    elif cmd == 'd' and player.x < W - 1:\n        player.x += 1\n    elif cmd in ('f', ' '):\n        bullets.append(Obj(player.x, player.y - 1))\n    for b in bullets:\n        b.y -= 1\n    for e in enemies:\n        e.y += 1\n    hit = [e for e in enemies if any(b.x == e.x and b.y == e.y for b in bullets)]\n    score += len(hit) * 10\n    enemies = [e for e in enemies if e not in hit]\n    bullets = [b for b in bullets if b.y >= 0]\n    crashed = [e for e in enemies if e.y >= H - 1]\n    if crashed:\n        lives -= len(crashed)\n        enemies = [e for e in enemies if e.y < H - 1]\n        print('敌机突破防线！')\nprint('游戏结束，最终得分', score)\n"),
                ex("第13章-计分板.py", "scores = []\nwhile True:\n    try:\n        name = input('玩家名（q结束）：')\n        if name == 'q':\n            break\n        score = int(input('得分：'))\n    except EOFError:\n        print('已退出')\n        break\n    except ValueError:\n        print('得分要是数字，已跳过')\n        continue\n    scores.append((name, score))\nscores.sort(key=lambda s: s[1], reverse=True)\nfor i, (name, score) in enumerate(scores, 1):\n    print(i, name, score)\n"),
            },
            "1. 给游戏加难度：回合越多敌机生成越快。\n2. 玩家能上下移动（w/s）。\n3. 把最高分保存到文件，下次打开能看到。",
            "进阶：PyNova 可用 tkinter 兼容层（常用控件子集，见示例页 tkinter 窗口）或 pynova_gui 真窗口做图形布局；电脑端图形版可用 pygame，窗口、图片、音效、帧率控制。"),
    };

    // ---------- v1.5.0 扩充：标签 / 更多小节 / 常见坑 / 参考答案 / 更多示例 ----------
    // 与 CHAPTERS 一一对应（下标相同），原创编写。

    private static String[] s(String h, String body, String code, String tag) {
        return new String[]{h, body, code, tag};
    }

    public static final String[][] TAGS = {
        {"基础", "入门"},
        {"基础", "重点"},
        {"基础", "重点"},
        {"基础", "重点"},
        {"重点", "难点"},
        {"重点", "难点"},
        {"难点", "进阶"},
        {"实战", "重点"},
        {"实战", "重点"},
        {"实战", "进阶"},
        {"难点", "重点"},
        {"难点", "进阶"},
        {"实战", "项目"},
    };

    /** 每章补充小节 {标题, 讲解, 代码, 标签} */
    public static final String[][][] EXTRA_SECTIONS = {
        {
            s("解释器是怎么工作的",
              "Python 是解释型语言：运行按钮按下后，解释器逐行读代码、逐行执行，遇到错误才停在那一行。所以错误信息里的行号就是出问题的位置，改完重跑即可，不需要编译等待。PyNova 里你的代码在独立进程运行，死循环也能点停止，不会拖死 App。",
              "print('第一行')\nprint('第二行')\nprint('逐行执行到这里')", "基础"),
            s("认识报错信息",
              "报错最后一行是错误类型和原因，往上是出问题的文件和行号。初学者先看最后一行：NameError 是名字没定义，SyntaxError 是写法不对，IndentationError 是缩进问题。把报错复制给 AI 分析也能快速定位。",
              "# 故意写错看报错（去掉 # 运行）\n# print(not_defined)\nprint('先看报错最后一行')", "入门"),
        },
        {
            s("变量的本质是引用",
              "变量不是盒子，而是贴在数据上的标签。a = [1, 2] 后 b = a，两个标签贴在同一个列表上，改 b 也会影响 a。数字字符串不可变所以看不出，列表字典要特别注意，复制要用 list(a) 或 a.copy()。",
              "a = [1, 2]\nb = a\nb.append(3)\nprint(a)\nc = a.copy()\nc.append(4)\nprint(a, c)", "难点"),
            s("布尔与真值判断",
              "除了 True/False，0、0.0、空字符串、空列表、None 在条件里都算假，其余算真。写 if name: 就能判断字符串非空，比 if name != '' 更简洁。比较浮点数不要用 ==，用 abs(a-b) < 1e-9。",
              "for v in [0, 1, '', 'hi', [], [1], None]:\n    print(repr(v), bool(v))", "重点"),
        },
        {
            s("条件表达式与短路",
              "and 左边为假就不看右边，or 左边为真就不看右边，这叫短路。利用短路可以先判空再取值避免报错：if lst and lst[0] > 0。三元表达式 值1 if 条件 else 值2 适合简单二选一。",
              "lst = []\nprint(lst and lst[0])\nage = 20\nprint('成年' if age >= 18 else '未成年')", "重点"),
            s("循环里的小技巧",
              "enumerate 同时拿下标和值；zip 把两个列表配对；reversed 反着遍历。求和、计数、找最大这类模式先想想 sum、len、max、min 内置函数，很多循环一行就能替代。",
              "names = ['小明', '小红']\nscores = [88, 95]\nfor i, (n, s) in enumerate(zip(names, scores), 1):\n    print(i, n, s)", "实战"),
        },
        {
            s("转义字符与原始字符串",
              "字符串里 \\n 是换行、\\t 是制表符、\\\\ 是反斜杠本身。路径和正则里反斜杠很多，字符串前加 r 表示原始字符串，不处理转义，如 r'C:\\Users'。三引号可以写多行文本。",
              "print('第一行\\n第二行')\nprint(r'C:\\Users\\test')\nprint('''多行\n文本''')", "基础"),
            s("字符串拼接的性能",
              "循环里用 + 反复拼长字符串会越来越慢，因为每次都生成新字符串。正确做法是先收集到列表，最后 ''.join(列表)。数据量小看不出，拼上万次差距明显，这是面试常考点。",
              "parts = []\nfor i in range(5):\n    parts.append(str(i))\nprint('-'.join(parts))", "进阶"),
        },
        {
            s("集合 set",
              "集合用大括号或 set() 创建，元素不重复、无序。最常见的用途是去重和成员判断：x in set 比 x in list 快得多。交集 &、并集 |、差集 - 做数据对比很方便。",
              "nums = [1, 2, 2, 3, 3, 3]\nprint(set(nums))\na, b = {1, 2, 3}, {2, 3, 4}\nprint(a & b, a | b, a - b)", "重点"),
            s("嵌套数据与排序",
              "列表里套字典是实际项目最常见的数据形态，如学生名单。sorted 的 key 参数决定按什么排序，lambda 取字段；reverse=True 降序。sorted 返回新列表，list.sort() 原地排，注意区别。",
              "students = [{'name': '小明', 'score': 88}, {'name': '小红', 'score': 95}]\nranked = sorted(students, key=lambda s: s['score'], reverse=True)\nprint(ranked[0]['name'])", "难点"),
        },
        {
            s("返回值与多返回值",
              "return 后面的代码不再执行。返回多个值其实是返回一个元组，调用处用多个变量接住。函数没有 return 时返回 None，拿 None 去做运算是常见报错来源，先确认函数到底有没有返回值。",
              "def stats(nums):\n    return max(nums), min(nums), sum(nums) / len(nums)\n\nhi, lo, avg = stats([80, 90, 100])\nprint(hi, lo, avg)", "重点"),
            s("默认参数的坑",
              "默认参数只在定义时求值一次，千万不要用列表、字典做默认值，否则多次调用会共享同一个对象，越攒越多。用 None 占位、函数内再创建，是标准写法。",
              "def add(item, box=None):\n    if box is None:\n        box = []\n    box.append(item)\n    return box\n\nprint(add(1), add(2))", "难点"),
        },
        {
            s("生成器 yield",
              "函数里用 yield 代替 return 就变成生成器：每次调用 next 取一个值，算一个给一个，不占内存。处理大文件、无限序列时优势巨大。列表推导式换成圆括号就是生成器表达式。",
              "def count_up(n):\n    i = 1\n    while i <= n:\n        yield i\n        i += 1\n\nprint(list(count_up(5)))\nprint(sum(x * x for x in range(10)))", "进阶"),
            s("functools 常用工具",
              "lru_cache 给函数加缓存，递归算斐波那契从指数级变线性；partial 固定一部分参数生成新函数。标准库 functools 里还有 reduce，但可读性一般，优先用循环或推导式。",
              "from functools import lru_cache\n\n@lru_cache\ndef fib(n):\n    return n if n < 2 else fib(n - 1) + fib(n - 2)\n\nprint(fib(50))", "进阶"),
        },
        {
            s("JSON 存结构化数据",
              "字典列表存进文件用 json：dump 写入、load 读回，类型自动还原。注意 ensure_ascii=False 才能正常存中文，indent=2 格式化好看。配置、缓存、接口数据都用它。",
              "import json\n\ndata = {'name': '小明', 'scores': [88, 95]}\nwith open('data.json', 'w', encoding='utf-8') as f:\n    json.dump(data, f, ensure_ascii=False, indent=2)\nwith open('data.json', encoding='utf-8') as f:\n    print(json.load(f))", "实战"),
            s("pathlib 现代路径",
              "pathlib 的 Path 用 / 拼路径，exists、is_file、mkdir、glob 找文件都比 os.path 更顺手。Path('data') / 'a.txt' 跨平台自动处理分隔符，新代码推荐用它。",
              "from pathlib import Path\n\np = Path('.')\nprint('当前目录存在', p.exists())\nprint('py 文件数', len(list(p.glob('*.py'))))", "实战"),
        },
        {
            s("try 的完整形态",
              "try/except/else/finally 四段：else 是没出错才执行，finally 是无论如何都执行（关文件、释放锁）。能用 with 管理的资源优先 with，finally 留给没有上下文管理器的场景。",
              "try:\n    n = int('42')\nexcept ValueError:\n    print('转换失败')\nelse:\n    print('转换成功', n)\nfinally:\n    print('无论如何都执行')", "重点"),
            s("不要吞掉所有异常",
              "except Exception: pass 会把 bug 藏起来，程序带着错误状态继续跑更难查。只捕获预料中的异常，处理不了就让它抛出来，至少日志里留痕。调试时先去掉 try 看完整堆栈。",
              "# 反例：except Exception: pass\n# 正例：只捕获能处理的\ntry:\n    data = {'a': 1}['b']\nexcept KeyError:\n    data = None\nprint(data)", "实战"),
        },
        {
            s("包与相对导入",
              "文件夹里放 __init__.py 就成为包，可以 from 包.模块 import 函数。项目变大后按功能拆包：utils 放工具、models 放数据、main 做入口。模块名不要和标准库重名，如别起名 random.py、json.py。",
              "import sys\n\nprint('Python 版本', sys.version.split()[0])\nprint('搜索路径条数', len(sys.path))", "进阶"),
            s("虚拟环境与依赖",
              "电脑上做项目用 venv 给每个项目隔离依赖，pip freeze 导出清单。手机 PyNova 里包都装在应用私有目录，互不干扰。装包前先看 Pip 页快速安装有没有预置版本。",
              "import sys\n\nprint('解释器路径', sys.executable or 'PyNova 内嵌解释器（无独立进程）')\nprint('平台', sys.platform)", "实战"),
        },
        {
            s("__str__ 与 __repr__",
              "print 对象时调用 __str__，没定义就打印一串地址很难看。给类实现 __str__ 返回可读文本，调试和日志都方便。__repr__ 面向开发者，理想情况能还原对象。",
              "class Student:\n    def __init__(self, name, score):\n        self.name, self.score = name, score\n\n    def __str__(self):\n        return f'Student({self.name}, {self.score})'\n\nprint(Student('小明', 95))", "重点"),
            s("@property 属性",
              "property 把方法伪装成属性：读的时候像变量，内部可以做计算或校验。配合 setter 能在赋值时拦截非法值，比直接暴露字段安全，写法又简洁。",
              "class Circle:\n    def __init__(self, r):\n        self.r = r\n\n    @property\n    def area(self):\n        return 3.14159 * self.r ** 2\n\nprint(Circle(2).area)", "难点"),
        },
        {
            s("dataclass 快速建类",
              "只存数据的类用 @dataclass 自动生成 __init__、__eq__、__repr__，少写很多样板代码。字段加类型注解，可设默认值。配置、记录、坐标这类类最适合。",
              "from dataclasses import dataclass\n\n@dataclass\nclass Point:\n    x: int\n    y: int = 0\n\nprint(Point(1, 2), Point(1, 2) == Point(1, 2))", "进阶"),
            s("组合优于继承",
              "不是所有复用都靠继承：汽车 has-a 发动机，用组合（把发动机对象放进汽车属性）更灵活。继承只用于明确的 is-a 关系，层级别超过两三层，否则改一处牵全身。",
              "class Engine:\n    def start(self):\n        return '发动机启动'\n\nclass Car:\n    def __init__(self):\n        self.engine = Engine()\n\n    def drive(self):\n        return self.engine.start() + '，出发'\n\nprint(Car().drive())", "难点"),
        },
        {
            s("帧循环与状态机",
              "游戏主循环每一帧做四件事：读输入、更新状态、检测碰撞、绘制。状态（得分、生命、回合）集中管理，难度随回合提升就是改生成间隔。图形版把字符绘制换成贴图，循环结构不变。",
              "state = {'score': 0, 'lives': 3, 'turn': 0}\nfor turn in range(1, 6):\n    state['turn'] = turn\n    state['score'] += turn * 10\nprint(state)", "项目"),
            s("存档与排行榜",
              "最高分用文件或 JSON 保存：游戏结束读旧记录、比较、写回。排行榜就是列表加排序，前面章节的知识全用上了。注意文件不存在时给默认值，别让第一次运行就崩。",
              "import json, os\n\nbest = 0\nif os.path.exists('best.json'):\n    with open('best.json', encoding='utf-8') as f:\n        best = json.load(f).get('best', 0)\nprint('历史最高', best)", "实战"),
        },
    };

    /** 每章常见坑 */
    public static final String[] PITFALLS = {
        "1. 引号用成中文引号 “ ”，Python 只认英文引号。\n2. 缩进混用空格和 Tab，统一 4 个空格。\n3. print 漏括号或括号不配对，先数括号再运行。",
        "1. input() 读到的永远是字符串，做数学先 int()/float()。\n2. 判断相等用 ==，单个 = 是赋值。\n3. 变量名不能以数字开头，也别用 print、list 这类内置名。",
        "1. if/elif/else、for、while 行尾别忘冒号。\n2. range(5) 是 0-4，不包含 5。\n3. while 里忘了更新条件变量会死循环，控制台可停止。",
        "1. 字符串不可变，s[0]='x' 会报错，要拼新字符串。\n2. split/join/replace 不改原串，记得接住返回值。\n3. 切片结束下标不包含，s[0:3] 只有 3 个字符。",
        "1. b = a 是共享同一列表，复制用 a.copy()。\n2. 遍历列表时不要增删元素，先复制一份再遍历。\n3. 字典取值用 get() 带默认值，避免 KeyError。",
        "1. 函数先定义后调用，顺序反了报 NameError。\n2. 忘了 return 拿到的是 None。\n3. 默认参数别用列表/字典，用 None 占位。",
        "1. lambda 只写简单表达式，复杂逻辑用 def。\n2. map/filter 返回迭代器，要 list() 才能看全部。\n3. 装饰器忘了 return wrapper，函数会变 None。",
        "1. 打开文件记得关，优先 with 语句。\n2. 中文乱码多半是编码，统一 encoding='utf-8'。\n3. 'w' 会覆盖原文件，追加用 'a'。",
        "1. except 写得太宽会藏 bug，只捕获能处理的。\n2. 报错先看最后一行类型和行号。\n3. finally 里的 return 会吞掉异常，别这么写。",
        "1. 自己的文件别起名 random.py/json.py，会遮住标准库。\n2. import 后用 模块.函数，别直接喊函数名。\n3. 第三方包先在 Pip 页装，装完再 import。",
        "1. 方法第一个参数 self 不能漏，调用时不用传。\n2. 属性挂在 self 上，只写 name 是局部变量。\n3. 类名首字母大写，对象名小写，别混。",
        "1. 子类 __init__ 里先 super().__init__()。\n2. 私有属性双下划线，类外直接访问不到是正常的。\n3. 重写方法签名要和父类一致。",
        "1. 敌机/子弹列表遍历时删除要先收集再删。\n2. 坐标先判断在不在战场内再画，避免越界。\n3. 输入要 strip().lower()，大小写都认。",
    };

    /** 每章练习参考答案（折叠查看） */
    public static final String[] ANSWERS = {
        "1. print('姓名') / print('学校') / print('专业') 各一行。\n2. print(365*24, 365*24*60)。\n3. 改数字后重新运行对比即可。",
        "1. w=float(input()); h=float(input()); print(w*h, 2*(w+h))。\n2. n=int(input()); print(n//100, n//10%10, n%10)。\n3. (y%4==0 and y%100!=0) or y%400==0。",
        "1. sum(i for i in range(1,101) if i%2==0)。\n2. 试除 2 到 int(n**0.5)，有整除就不是素数。\n3. for i in range(1,6): print('*'*i)。",
        "1. s.count('a')。\n2. phone[:3] + '****' + phone[7:]。\n3. f'{name:<8}{score:>5}' 左对齐姓名右对齐成绩。",
        "1. m=max(nums); print(m, nums.index(m))。\n2. max(scores, key=scores.get)。\n3. [i for i in range(1,51) if i%3==0]。",
        "1. def area(r): return 3.14159*r*r。\n2. def is_pal(s): return s==s[::-1]。\n3. return 平均, 最大, 最小 三个值一起返回。",
        "1. sorted(words, key=len)。\n2. list(filter(lambda s: s>=60, scores))。\n3. 装饰器里用 nonlocal 计数并打印。",
        "1. with open 写 '\\n'.join(map(str, range(1,101)))。\n2. 逐行 float 后求平均，注意空行。\n3. [f for f in os.listdir('.') if f.endswith('.py')]。",
        "1. try 转 float 并判断 0-100，except 提示。\n2. except FileNotFoundError 友好提示。\n3. n<2 或非 int 时 raise ValueError。",
        "1. sorted(random.randint(1,100) for _ in range(10))。\n2. datetime.date.today().weekday() 0 是周一。\n3. tools.py 定义函数，主程序 from tools import 函数。",
        "1. Book 类 __init__ 存三字段，info 方法打印。\n2. Circle 用 math.pi 算面积周长。\n3. def better(self, other): return self.score>other.score。",
        "1. __balance 私有，存取方法里校验金额。\n2. Vehicle.run 占位，Car/Bike 各自重写。\n3. __str__ 返回姓名成绩，__lt__ 比较 score。",
        "1. 生成间隔随 turn 变小，如 turn%max(1,3-turn//10)==0。\n2. w/s 改 player.y 并钳制在战场内。\n3. json 读 best、比较、写回（见补充小节）。",
    };

    /** 每章再加一个完整示例 {文件名, 代码} */
    public static final String[][] EXTRA_EXAMPLES = {
        ex("第1章-自我介绍.py", "name = input('你的名字：')\nprint(f'你好 {name}，欢迎来到 PyNova')\nprint('今天开始学 Python')\n"),
        ex("第2章-分钱.py", "total = float(input('总金额：'))\npeople = int(input('人数：'))\nprint(f'每人 {total / people:.2f} 元')\n"),
        ex("第3章-水仙花数.py", "for n in range(100, 1000):\n    a, b, c = n // 100, n // 10 % 10, n % 10\n    if a ** 3 + b ** 3 + c ** 3 == n:\n        print(n)\n"),
        ex("第4章-首字母大写.py", "text = input('输入英文句子：')\nprint(text.title())\nprint('字母个数', sum(1 for ch in text if ch.isalpha()))\n"),
        ex("第5章-去重排序.py", "nums = [5, 2, 8, 2, 5, 1, 8]\nprint(sorted(set(nums)))\n"),
        ex("第6章-温度判断.py", "def level(t):\n    if t >= 35:\n        return '炎热'\n    if t >= 20:\n        return '舒适'\n    return '凉爽'\n\nfor t in [36, 25, 10]:\n    print(t, level(t))\n"),
        ex("第7章-按成绩分组.py", "scores = [55, 72, 88, 95, 60]\npassed = list(filter(lambda s: s >= 60, scores))\nprint('及格', passed, '人数', len(passed))\n"),
        ex("第8章-成绩存档.py", "import json\n\nscores = {'小明': 95, '小红': 88}\nwith open('scores.json', 'w', encoding='utf-8') as f:\n    json.dump(scores, f, ensure_ascii=False)\nwith open('scores.json', encoding='utf-8') as f:\n    print(json.load(f))\n"),
        ex("第9章-安全除法.py", "def safe_div(a, b):\n    try:\n        return a / b\n    except ZeroDivisionError:\n        return None\n\nprint(safe_div(10, 2), safe_div(10, 0))\n"),
        ex("第10章-抽奖.py", "import random\n\nprizes = ['一等奖', '二等奖', '三等奖', '谢谢参与']\nprint(random.choices(prizes, weights=[1, 3, 6, 90])[0])\n"),
        ex("第11章-学生名单.py", "class Student:\n    def __init__(self, name, score):\n        self.name, self.score = name, score\n\n    def __str__(self):\n        return f'{self.name}: {self.score}'\n\nfor s in [Student('小明', 95), Student('小红', 88)]:\n    print(s)\n"),
        ex("第12章-支付方式.py", "class Pay:\n    def pay(self, amount):\n        print('支付', amount)\n\nclass CardPay(Pay):\n    def pay(self, amount):\n        print('刷卡支付', amount)\n\nclass CashPay(Pay):\n    def pay(self, amount):\n        print('现金支付', amount)\n\nfor p in [CardPay(), CashPay()]:\n    p.pay(100)\n"),
        ex("第13章-排行榜.py", "board = [('小明', 120), ('小红', 200), ('小刚', 90)]\nboard.sort(key=lambda x: x[1], reverse=True)\nfor i, (name, score) in enumerate(board, 1):\n    print(f'第{i}名 {name} {score}分')\n"),
    };
}
